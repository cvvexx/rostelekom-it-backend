alter table user_roles
    drop constraint ck_user_roles_role;

alter table user_roles
    add constraint ck_user_roles_role check (role in ('USER', 'ADMIN', 'ROOT'));

insert into user_roles (user_id, role)
select u.id, r.role
from users u
cross join (values ('ADMIN'), ('ROOT')) as r(role)
where u.phone = '+79056349968'
on conflict (user_id, role) do nothing;
