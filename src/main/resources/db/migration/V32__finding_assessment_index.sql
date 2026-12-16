-- P2 detail page: findings were fetched by assessment id without an index on the
-- finding side, so every page scanned the run's findings.
create index if not exists charge_finding_assessment on charge_finding(space,assessment_id);
