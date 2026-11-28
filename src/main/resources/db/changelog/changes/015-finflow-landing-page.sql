--liquibase formatted sql

--changeset finflow:015-finflow-landing-page

-- FinFlow users land on the employee site after signing in.
UPDATE tenants
SET landing_path = '/finflow/index.html'
WHERE slug = 'finflow';
