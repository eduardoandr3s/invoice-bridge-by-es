alter table invoice add constraint invoice_company_key unique (company_id, id);

-- Una entrega está en la cola mientras next_run_at tiene valor. Las de V4 conservan las columnas vacías.
alter table delivery add column company_id bigint;
alter table delivery add column actor varchar(255);
alter table delivery add column attempt integer default 0 not null;
alter table delivery add column next_run_at timestamp with time zone;

alter table delivery add constraint delivery_company_fk
    foreign key (company_id, invoice_id) references invoice(company_id, id);
alter table delivery add constraint delivery_attempt_check check (attempt between 0 and 3);
alter table delivery add constraint delivery_queue_check check (
    next_run_at is null
    or (status = 'ACTIVE' and company_id is not null and actor is not null and attempt > 0)
);
create index delivery_queue_idx on delivery(provider, gateway, next_run_at);
