import { describe, expect, it } from 'vitest';
import { buildOnboardingSteps, type OnboardingInput } from './GettingStarted';

const empty: OnboardingInput = {
  datasetCount: 0,
  versionCount: 0,
  hasPublishedVersion: false,
  sutCount: 0,
  taskCount: 0,
};

describe('三步上线状态推导', () => {
  it('空项目三步都未完成，并给出首个可执行入口', () => {
    const steps = buildOnboardingSteps(empty);
    expect(steps.map((step) => step.done)).toEqual([false, false, false]);
    expect(steps[0].detail).toContain('还没有数据集');
    expect(steps[0].action.label).toBe('注册数据集');
    expect(steps[1].detail).toContain('还没有被测对象');
    expect(steps[2].detail).toContain('还没有评测任务');
  });

  it('有数据集但版本未发布时，说明卡在复核与扫描', () => {
    const steps = buildOnboardingSteps({
      ...empty,
      datasetCount: 2,
      versionCount: 3,
      hasPublishedVersion: false,
    });
    expect(steps[0].done).toBe(false);
    expect(steps[0].detail).toContain('但都未发布');
    expect(steps[0].action.label).toBe('去发布版本');
  });

  it('已发布版本后第一步完成，后续步骤仍按真实计数判断', () => {
    const steps = buildOnboardingSteps({
      ...empty,
      datasetCount: 1,
      versionCount: 4,
      hasPublishedVersion: true,
    });
    expect(steps[0].done).toBe(true);
    expect(steps[0].detail).toContain('已有已发布版本');
    expect(steps[1].done).toBe(false);
  });

  it('三步全部具备时都标记完成，且指向查看入口', () => {
    const steps = buildOnboardingSteps({
      datasetCount: 3,
      versionCount: 6,
      hasPublishedVersion: true,
      sutCount: 2,
      taskCount: 5,
    });
    expect(steps.every((step) => step.done)).toBe(true);
    expect(steps.map((step) => step.action.label)).toEqual([
      '查看数据资产',
      '查看被测对象',
      '查看评测任务',
    ]);
  });
});
