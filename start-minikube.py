#!/usr/bin/env python3

from __future__ import annotations

import argparse
import json
import os
import secrets as random_secrets
import subprocess
import sys
from pathlib import Path
from typing import Dict, Iterator, Optional, TypedDict


class ComposeService(TypedDict):
    environment: Dict[str, str]


class ComposeConfig(TypedDict):
    services: Dict[str, ComposeService]

ROOT = Path(__file__).resolve().parent
PROFILE = "rostelekom-dev"
NAMESPACE = "rostelekom-dev"
MINIKUBE = ["minikube", "-p", PROFILE]
COMPOSE = ["docker", "compose", "-p", "backend", "--env-file", ".env.dev", "-f", "docker-compose.dev.yml"]
CLUSTER = [*MINIKUBE, "kubectl", "--", "--context", PROFILE]
TARGET = [*CLUSTER, "-n", NAMESPACE]
APP_ENV: dict[str, dict[str, str]] = {
    "user-service": {"REDIS_HOST": "redis"},
    "billing-service": {
        "USER_SERVICE_URI": "http://user-service:8081",
        "KAFKA_BOOTSTRAP_SERVERS": "kafka:29092",
    },
    "services-service": {
        "USER_SERVICE_URI": "http://user-service:8081",
        "BILLING_SERVICE_URI": "http://billing-service:8082",
        "KAFKA_BOOTSTRAP_SERVERS": "kafka:29092",
    },
    "gateway-service": {
        "USER_SERVICE_URI": "http://user-service:8081",
        "BILLING_SERVICE_URI": "http://billing-service:8082",
        "SERVICES_SERVICE_URI": "http://services-service:8083",
        "REDIS_HOST": "redis",
    },
}
APP_KEYS: dict[str, tuple[str, ...]] = {
    "user-service": ("REDIS_PORT", "SERVICES_SERVICE_SECRET", "OTP_EXPOSE_CODE"),
    "billing-service": ("PAYMENT_PROVIDER", "YOOKASSA_SHOP_ID", "YOOKASSA_SECRET_KEY", "YOOKASSA_RETURN_URL"),
    "services-service": ("SERVICES_SERVICE_SECRET",),
    "gateway-service": (),
}
JWT_DEFAULTS = {"JWT_ISSUER": "http://localhost:8081", "JWT_AUDIENCE": "rostelekom"}
DATABASES: dict[str, str] = {"user-service": "users", "billing-service": "billings", "services-service": "services"}


def run(args: list[str], *, stdin: Optional[str] = None) -> None:
    subprocess.run(args, cwd=ROOT, check=True, input=stdin, encoding="utf-8")


def read_output(args: list[str]) -> str:
    return subprocess.check_output(args, cwd=ROOT, encoding="utf-8")


def secrets(services: dict[str, ComposeService]) -> Iterator[tuple[str, dict[str, str]]]:
    # Compose resolves .env.dev for the databases, including quoting and variable interpolation.
    env = services["users_db"]["environment"]
    for app, network_env in APP_ENV.items():
        settings = {"SPRING_PROFILES_ACTIVE": "dev", **network_env}
        keys = (*APP_KEYS[app], *JWT_DEFAULTS)
        settings.update({key: env[key] for key in keys if env.get(key) is not None})
        if app == "gateway-service":
            settings.update({key: os.environ.get(key, env.get(key)) or default
                             for key, default in JWT_DEFAULTS.items()})
        if app in DATABASES:
            db = DATABASES[app]
            db_env = services[f"{db}_db"]["environment"]
            yield f"{db}-db", {key: db_env[key] for key in ("POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD")}
            prefix = db.upper() + "_DB_"
            settings.update({
                prefix + "HOST": f"{db}-db", prefix + "PORT": "5432",
                prefix + "NAME": db_env["POSTGRES_DB"], prefix + "USER": db_env["POSTGRES_USER"],
                prefix + "PASSWORD": db_env["POSTGRES_PASSWORD"],
            })
        yield app, settings


def prepare_dev_env() -> None:
    path = ROOT / ".env.dev"
    if path.exists():
        return
    template = (ROOT / ".env.example").read_text(encoding="utf-8")
    defaults = {"PAYMENT_PROVIDER": "stub", "SERVICES_SERVICE_SECRET": random_secrets.token_hex(32)}
    lines = []
    for line in template.splitlines():
        key, _, _value = line.partition("=")
        lines.append(f"{key}={defaults[key]}" if key in defaults else line)
    with path.open("x", encoding="utf-8") as output:
        output.write("\n".join(lines) + "\n")
    print("Created .env.dev with the local stub payment provider.", flush=True)


def start(rebuild: bool) -> None:
    prepare_dev_env()
    config: ComposeConfig = json.loads(read_output([*COMPOSE, "config", "--format", "json"]))
    images = read_output(["docker", "image", "ls", "--format", "{{.Repository}}:{{.Tag}}"]).splitlines()
    try:
        run([*MINIKUBE, "start", "--driver=docker", "--keep-context",
             "--addons=storage-provisioner,default-storageclass"])
    except subprocess.CalledProcessError:
        journal = subprocess.run(
            ["docker", "exec", PROFILE, "journalctl", "-u", "kubelet", "-b", "-n", "500", "--no-pager"],
            cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace",
        )
        for line in journal.stdout.splitlines():
            if '"command failed"' in line:
                print(line, file=sys.stderr)
                break
        raise
    for app in APP_ENV:
        image = f"backend-{app}:latest"
        if rebuild or image not in images:
            run(["docker", "build", "-f", f"{app}/Dockerfile", "-t", image, "."])
        run([*MINIKUBE, "image", "load", "--daemon", image])

    namespace = {"apiVersion": "v1", "kind": "Namespace", "metadata": {"name": NAMESPACE}}
    run([*CLUSTER, "apply", "-f", "-"], stdin=json.dumps(namespace))
    for name, settings in secrets(config["services"]):
        secret = {"apiVersion": "v1", "kind": "Secret", "metadata": {"name": name + "-env", "namespace": NAMESPACE},
                  "type": "Opaque", "stringData": settings}
        run([*TARGET, "apply", "--server-side", "--field-manager=rostelekom-dev", "-f", "-"], stdin=json.dumps(secret))

    existing = read_output([*TARGET, "get", "deployment", "-o", "name"]).splitlines()
    run([*TARGET, "apply", "-f", "k8s"])
    for app in APP_ENV:
        if f"deployment.apps/{app}" in existing:
            run([*TARGET, "rollout", "restart", f"deployment/{app}"])
    run([*TARGET, "wait", "--for=condition=Available", "deployment", "--all", "--timeout=5m"])
    for app in APP_ENV:
        run([*TARGET, "rollout", "status", f"deployment/{app}", "--timeout=3m"])
    run([*TARGET, "port-forward", "--address=0.0.0.0", "service/gateway-service", "8091:8080"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rebuild", action="store_true", help="rebuild existing application images before loading them")
    try:
        start(parser.parse_args().rebuild)
    except FileNotFoundError as error:
        sys.exit(f"File or command not found: {error.filename or error}")
    except subprocess.CalledProcessError as error:
        sys.exit(f"Command failed ({error.returncode}): {' '.join(error.cmd)}")
    except KeyboardInterrupt:
        sys.exit(130)
