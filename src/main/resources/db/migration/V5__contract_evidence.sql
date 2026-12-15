create table tariff_candidate(
 id uuid primary key, space varchar(100) not null, actor varchar(80) not null,
 source_hash char(64) not null, masked_source text not null, prediction jsonb not null,
 model text not null, prompt_version text not null, created_at timestamptz default now(),
 unique(space,id)
);
alter table tariff_version add column candidate_id uuid;
alter table tariff_version add foreign key(space,candidate_id) references tariff_candidate(space,id);
