import { Form, Input, InputNumber, Radio, Select, Switch, type FormInstance } from 'antd';
import { parseObject } from '../lib/pipeline';

export type PluginConfigMode = 'form' | 'json';

type PropertySchema = Record<string, unknown>;

/** 判断插件配置能否用基础字段表单表达；复杂结构保留 JSON 高级模式。 */
export function isSimpleConfigSchema(schema?: Record<string, unknown>) {
  if (!schema) {
    return false;
  }
  const properties = schema.properties as Record<string, unknown> | undefined;
  if (!properties || typeof properties !== 'object' || Array.isArray(properties)) {
    return false;
  }
  const simpleFields = Object.values(properties).every((raw) => {
    if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
      return false;
    }
    const value = raw as PropertySchema;
    const enumValues = value.enum;
    return (
      ['string', 'number', 'integer', 'boolean'].includes(String(value.type)) &&
      (!enumValues ||
        (Array.isArray(enumValues) && enumValues.every((item) => typeof item === 'string')))
    );
  });
  const complexKeywords = [
    'oneOf',
    'anyOf',
    'allOf',
    'if',
    'dependentSchemas',
    'patternProperties',
  ];
  return simpleFields && !complexKeywords.some((key) => key in schema);
}

/** 生成表单与高级 JSON 两种模式共用的初始值，避免切换时丢失已填内容。 */
export function pluginConfigInitialValues(config: Record<string, unknown>) {
  return {
    parameters: config,
    configJson: JSON.stringify(config, null, 2),
  };
}

/**
 * 从表单值提取插件参数；表单模式只保留已填写字段，JSON 模式先做对象合法性校验。
 */
export function readPluginConfig(
  values: Record<string, unknown>,
  schema: Record<string, unknown> | undefined,
  mode: PluginConfigMode,
): Record<string, unknown> {
  if (isSimpleConfigSchema(schema) && mode === 'form') {
    const parameters = values.parameters;
    if (!parameters || typeof parameters !== 'object' || Array.isArray(parameters)) {
      return {};
    }
    return Object.fromEntries(
      Object.entries(parameters as Record<string, unknown>).filter(
        ([, value]) => value !== undefined,
      ),
    );
  }
  const text = values.configJson;
  if (typeof text !== 'string') {
    throw new Error('请输入 JSON 配置对象');
  }
  return parseObject(text);
}

/** 高级 JSON 输入的即时校验，提交前仍由 readPluginConfig 再做一次对象校验。 */
function jsonObjectRule() {
  return {
    validator: async (_: unknown, value: unknown) => {
      parseObject(String(value ?? ''));
    },
  };
}

/**
 * 按插件 configSchema 渲染参数字段；无法用基础表单表达时自动回退到 JSON 编辑器。
 * 必须放在已有的 antd Form 内使用。
 */
export function PluginConfigFields({
  schema,
  mode,
  prefix = ['parameters'],
  jsonField = 'configJson',
  disabled,
}: {
  schema?: Record<string, unknown>;
  mode: PluginConfigMode;
  prefix?: (string | number)[];
  jsonField?: string;
  disabled?: boolean;
}) {
  if (isSimpleConfigSchema(schema) && mode === 'form') {
    const properties = schema!.properties as Record<string, PropertySchema>;
    const required = Array.isArray(schema!.required) ? (schema!.required as string[]) : [];
    return (
      <>
        {Object.entries(properties).map(([name, property]) => {
          /** 优先用 schema 的 title/description，缺失时才回退字段名。 */
          const title =
            typeof property.title === 'string' && property.title.trim() ? property.title : name;
          const description =
            typeof property.description === 'string' ? property.description : undefined;
          const enumNames = Array.isArray(property.enumNames)
            ? (property.enumNames as unknown[]).map(String)
            : undefined;
          const defaultInitialValue =
            property.default !== undefined
              ? property.default
              : property.type === 'boolean'
                ? false
                : undefined;
          const renderParameterInput = () => {
            if (Array.isArray(property.enum)) {
              return (
                <Select
                  allowClear
                  disabled={disabled}
                  options={property.enum.map((value, index) => ({
                    value: String(value),
                    label: enumNames?.[index] ?? String(value),
                  }))}
                />
              );
            } else if (property.type === 'boolean') {
              return <Switch disabled={disabled} />;
            } else if (property.type === 'number' || property.type === 'integer') {
              return (
                <InputNumber
                  disabled={disabled}
                  style={{ width: '100%' }}
                  min={typeof property.minimum === 'number' ? property.minimum : undefined}
                  max={typeof property.maximum === 'number' ? property.maximum : undefined}
                  precision={property.type === 'integer' ? 0 : undefined}
                />
              );
            } else {
              return (
                <Input
                  disabled={disabled}
                  maxLength={
                    typeof property.maxLength === 'number' ? property.maxLength : undefined
                  }
                />
              );
            }
          };
          return (
            <Form.Item
              key={name}
              name={[...prefix, name]}
              label={title}
              tooltip={description}
              extra={description}
              initialValue={defaultInitialValue}
              valuePropName={property.type === 'boolean' ? 'checked' : 'value'}
              rules={[
                {
                  required: required.includes(name),
                  message: `请填写「${title}」`,
                },
              ]}
            >
              {renderParameterInput()}
            </Form.Item>
          );
        })}
      </>
    );
  }
  return (
    <Form.Item
      name={jsonField}
      label="JSON 配置"
      rules={[{ required: true, message: '请输入 JSON 配置' }, jsonObjectRule()]}
    >
      <Input.TextArea
        rows={8}
        maxLength={65536}
        spellCheck={false}
        className="code-input"
        disabled={disabled}
      />
    </Form.Item>
  );
}

/** 简单 Schema 才显示表单/JSON 切换；复杂 Schema 固定使用 JSON。 */
export function PluginConfigModeSwitch({
  form,
  schema,
  mode,
  onChange,
  disabled,
}: {
  form: FormInstance;
  schema?: Record<string, unknown>;
  mode: PluginConfigMode;
  onChange: (mode: PluginConfigMode) => void;
  disabled?: boolean;
}) {
  if (!isSimpleConfigSchema(schema)) {
    return null;
  }
  return (
    <Radio.Group
      value={mode}
      disabled={disabled}
      onChange={(event) => {
        const next = event.target.value as PluginConfigMode;
        try {
          const config = readPluginConfig(form.getFieldsValue(true), schema, mode);
          form.setFieldsValue(pluginConfigInitialValues(config));
        } catch {
          // 当前 JSON 尚不合法时保留原文，切换后仍由表单校验提示修正。
        }
        onChange(next);
      }}
      options={[
        { value: 'form', label: '字段表单' },
        { value: 'json', label: '高级 JSON' },
      ]}
      style={{ marginBottom: 16 }}
    />
  );
}
