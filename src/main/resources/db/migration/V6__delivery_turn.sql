-- Último turno de cada empresa en la cola de un proveedor. Cero si aún no ha tenido ninguno.
create table delivery_turn (
    provider varchar(20) not null,
    company_id bigint not null references company(id),
    last_turn bigint default 0 not null,
    primary key (provider, company_id)
);
create index delivery_turn_order_idx on delivery_turn(provider, last_turn, company_id);

create index delivery_company_queue_idx on delivery(provider, gateway, company_id, next_run_at);
drop index delivery_queue_idx;
