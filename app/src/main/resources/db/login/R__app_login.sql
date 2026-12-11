-- The login the application connects with. It has no rights of its own beyond omnipay_runtime.
-- Where an operator has already created this user (production), nothing is changed.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${appUser}') THEN
        CREATE ROLE "${appUser}" LOGIN PASSWORD '${appPassword}' IN ROLE omnipay_runtime;
    END IF;
END;
$$;
