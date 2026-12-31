create table invoice_line (
    invoice_id bigint not null references invoice(id),
    position integer not null check (position between 1 and 100),
    description varchar(200) not null check (length(trim(description)) > 0),
    quantity numeric(9,3) not null check (quantity > 0),
    unit_price numeric(14,2) not null check (unit_price >= 0),
    tax_percent numeric(5,2) not null check (tax_percent between 0 and 100),
    discount_percent numeric(5,2) not null check (discount_percent between 0 and 100),
    gross numeric(14,2) not null check (gross >= 0),
    discount numeric(14,2) not null check (discount between 0 and gross),
    net numeric(14,2) not null check (net = gross - discount),
    tax numeric(14,2) not null check (tax >= 0),
    amount numeric(14,2) not null check (amount = net + tax),
    primary key (invoice_id, position)
);
