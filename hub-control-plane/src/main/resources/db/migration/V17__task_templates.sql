-- 每个草稿只能发布一次，不得变更已登记版本的内容或键。
CREATE TABLE task_templates (
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    template_id varchar(64) NOT NULL,
    version varchar(64) NOT NULL,
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object'),
    published boolean NOT NULL DEFAULT false,
    PRIMARY KEY (project_id, template_id, version)
);

CREATE FUNCTION protect_task_template() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.published OR TG_OP = 'DELETE' OR NOT NEW.published
       OR (to_jsonb(NEW) - 'published') IS DISTINCT FROM (to_jsonb(OLD) - 'published') THEN
        RAISE EXCEPTION 'immutable template version';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER task_templates_immutable BEFORE UPDATE OR DELETE ON task_templates
    FOR EACH ROW EXECUTE FUNCTION protect_task_template();
