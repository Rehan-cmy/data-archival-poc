-- DB core (plan 5.2). Column types are not given by the plan: bigint ids, text for names/codes (assumption).
CREATE TABLE IF NOT EXISTS customer (
    id     bigint PRIMARY KEY,
    name   text,
    active boolean
);
CREATE TABLE IF NOT EXISTS customer_business (
    id            bigint PRIMARY KEY,
    name          text,
    identifier    text,
    active        boolean,
    customer_id   bigint,
    customer_name text
);
CREATE TABLE IF NOT EXISTS system_master (
    id              bigint PRIMARY KEY,
    name_en         text,
    identifier_code text,
    type_identifier text,
    active          boolean
);
CREATE TABLE IF NOT EXISTS customer_business_site (
    id                     bigint PRIMARY KEY,
    name                   text,
    aliasname              text,
    active                 boolean,
    customer_business_id   bigint,
    customer_business_name text,
    region_id              bigint NULL,
    region                 text NULL,
    time_zone              text NULL,
    is_lab                 boolean,
    is_external_clinic     boolean
);

-- Seed: customers 1, 2; businesses 11 (cust 1), 21 (cust 2); regions 501, 502 plus one non-REGN row to be ignored.
INSERT INTO customer (id, name, active) VALUES
    (1, 'Synthetic Customer 1', true), (2, 'Synthetic Customer 2', true)
ON CONFLICT (id) DO NOTHING;
INSERT INTO customer_business (id, name, identifier, active, customer_id, customer_name) VALUES
    (11, 'Synthetic Business 11', 'BUS-11', true, 1, 'Synthetic Customer 1'),
    (21, 'Synthetic Business 21', 'BUS-21', true, 2, 'Synthetic Customer 2')
ON CONFLICT (id) DO NOTHING;
INSERT INTO system_master (id, name_en, identifier_code, type_identifier, active) VALUES
    (501, 'Region North', 'RG-N', 'REGN', true),
    (502, 'Region South', 'RG-S', 'REGN', true),
    (901, 'Not a region', 'CT-1', 'CITY', true)
ON CONFLICT (id) DO NOTHING;
-- Sites: 111 (region 501, Asia/Dubai), 112 (no region), 113 (region 502, no time zone), 211 (region 501).
-- Time zones for 112 and 211 are not specified by the plan: Asia/Dubai is assumed so only the documented gaps exist.
INSERT INTO customer_business_site
    (id, name, aliasname, active, customer_business_id, customer_business_name, region_id, region, time_zone, is_lab, is_external_clinic) VALUES
    (111, 'Synthetic Site 111', 'S111', true, 11, 'Synthetic Business 11', 501, 'Region North', 'Asia/Dubai', false, false),
    (112, 'Synthetic Site 112', 'S112', true, 11, 'Synthetic Business 11', NULL, NULL, 'Asia/Dubai', false, false),
    (113, 'Synthetic Site 113', 'S113', true, 11, 'Synthetic Business 11', 502, 'Region South', NULL, false, false),
    (211, 'Synthetic Site 211', 'S211', true, 21, 'Synthetic Business 21', 501, 'Region North', 'Asia/Dubai', false, false)
ON CONFLICT (id) DO NOTHING;
