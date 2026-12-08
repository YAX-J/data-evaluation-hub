import { describe, expect, it } from 'vitest';
import {
  isSimpleConfigSchema,
  pluginConfigInitialValues,
  readPluginConfig,
} from './PluginConfigForm';

const schema = {
  type: 'object',
  required: ['threshold', 'limit'],
  properties: {
    threshold: { type: 'number' },
    limit: { type: 'integer' },
    dryRun: { type: 'boolean' },
    mode: { type: 'string', enum: ['strict', 'loose'] },
  },
};

describe('plugin config schema form', () => {
  it('accepts flat primitive schemas and rejects complex compositions', () => {
    expect(isSimpleConfigSchema(schema)).toBe(true);
    expect(
      isSimpleConfigSchema({
        type: 'object',
        properties: { nested: { type: 'object' } },
      }),
    ).toBe(false);
    expect(isSimpleConfigSchema({ ...schema, oneOf: [] })).toBe(false);
    expect(isSimpleConfigSchema(undefined)).toBe(false);
  });
  it('keeps form and JSON representations in sync for mode switching', () => {
    expect(pluginConfigInitialValues({ threshold: 0.8 })).toEqual({
      parameters: { threshold: 0.8 },
      configJson: '{\n  "threshold": 0.8\n}',
    });
  });
  it('extracts form parameters without undefined values and validates advanced JSON', () => {
    expect(
      readPluginConfig(
        { parameters: { threshold: 0.8, limit: undefined, dryRun: false } },
        schema,
        'form',
      ),
    ).toEqual({ threshold: 0.8, dryRun: false });
    expect(readPluginConfig({ configJson: '{"threshold":0.8}' }, schema, 'json')).toEqual({
      threshold: 0.8,
    });
    expect(() => readPluginConfig({ configJson: '[]' }, schema, 'json')).toThrow('JSON 对象');
    expect(() => readPluginConfig({ parameters: null }, schema, 'json')).toThrow('JSON');
  });
});
