create table tariff_version(
 id uuid primary key, space varchar(100) not null, carrier varchar(80) not null,
 contract varchar(80) not null, start_date date not null, end_date date not null,
 divisor integer not null check(divisor>0), terms jsonb not null,
 author varchar(80) not null, published_by varchar(80),published_at timestamptz,
 check(end_date>=start_date)
);
create index tariff_period on tariff_version(space,carrier,contract,start_date,end_date);
