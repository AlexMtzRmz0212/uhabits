create table if not exists Chains (
    uuid text primary key not null,
    name text not null default '',
    one_step integer not null default 0
);
alter table habits add column chain text not null default '';
alter table habits add column chain_position integer not null default 0;
alter table habits add column chain_wait integer not null default 0;
alter table Repetitions add column done_at integer;
