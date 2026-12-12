import { useState } from 'react';
import { Link } from 'react-router-dom';
import { CheckCircle2, Circle, ChevronDown, ChevronUp } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';

/** 上线检查的输入：全部来自真实查询，不用本地标记冒充完成。 */
export type OnboardingInput = {
  datasetCount: number;
  /** 最近一个数据集的版本数（检查范围有限，界面会说明）。 */
  versionCount: number;
  /** 最近一个数据集是否存在已发布版本。 */
  hasPublishedVersion: boolean;
  sutCount: number;
  taskCount: number;
};

export type OnboardingStep = {
  key: 'dataset' | 'sut' | 'eval';
  title: string;
  done: boolean;
  /** 当前卡点说明；已完成时给出已具备的条件。 */
  detail: string;
  action: { to: string; label: string };
};

/**
 * 由真实查询结果推导三步上线的状态与卡点。
 *
 * 设计原因：新用户在第 5 步（发起评测）才发现缺第 3 步的产物，只能失败重来；
 * 这里把「发布数据版本 → 注册被测对象 → 发起评测」的完成状态与下一步摊开。
 *
 * @param input 项目内真实计数与发布状态。
 * @returns 三个步骤的状态、说明与下一步入口。
 */
export function buildOnboardingSteps(input: OnboardingInput): OnboardingStep[] {
  const datasetStep: OnboardingStep = input.hasPublishedVersion
    ? {
        key: 'dataset',
        title: '发布一个数据版本',
        done: true,
        detail: `最近数据集已有已发布版本（共 ${input.versionCount} 个版本）`,
        action: { to: '/datasets', label: '查看数据资产' },
      }
    : {
        key: 'dataset',
        title: '发布一个数据版本',
        done: false,
        detail:
          input.datasetCount === 0
            ? '还没有数据集：先注册并导入数据'
            : input.versionCount === 0
              ? `已注册 ${input.datasetCount} 个数据集，但还没有任何版本：导入后生成草稿`
              : `已有 ${input.versionCount} 个版本，但都未发布：完成隐私复核与防泄漏扫描后发布`,
        action: { to: '/datasets', label: input.datasetCount === 0 ? '注册数据集' : '去发布版本' },
      };

  const sutStep: OnboardingStep = input.sutCount
    ? {
        key: 'sut',
        title: '注册被测对象',
        done: true,
        detail: `已登记 ${input.sutCount} 个被测对象版本（连通性请在详情页测试）`,
        action: { to: '/suts', label: '查看被测对象' },
      }
    : {
        key: 'sut',
        title: '注册被测对象',
        done: false,
        detail: '还没有被测对象：登记适配器与服务版本，并测试连通性',
        action: { to: '/suts', label: '注册被测对象' },
      };

  const evalStep: OnboardingStep = input.taskCount
    ? {
        key: 'eval',
        title: '发起首次评测',
        done: true,
        detail: `已有 ${input.taskCount} 个评测任务`,
        action: { to: '/evaluations', label: '查看评测任务' },
      }
    : {
        key: 'eval',
        title: '发起首次评测',
        done: false,
        detail: '还没有评测任务：选择套件与被测对象发起首次评测',
        action: { to: '/evaluations', label: '发起评测' },
      };

  return [datasetStep, sutStep, evalStep];
}

/**
 * 三步上线检查清单：挂在概览页指标区之后，全部完成后收为一行状态条。
 *
 * 检查范围说明：发布状态只检查「最近一个数据集」的版本，避免为每个数据集发 N 次请求；
 * 界面会写明该范围，不把它当成全项目扫描结果。
 */
export function GettingStarted() {
  const { ready } = useWorkspace();
  const [expanded, setExpanded] = useState(false);
  const datasets = useProjectQuery(
    ['onboarding-datasets'],
    (p, signal) => api.datasets(p, 1, '', signal, 20),
    { enabled: ready },
  );
  const firstDataset = datasets.data?.items[0]?.id;
  const versions = useProjectQuery(
    ['onboarding-versions', firstDataset],
    (p, signal) => api.versions(p, firstDataset!, 1, signal),
    { enabled: !!firstDataset },
  );
  const suts = useProjectQuery(['onboarding-suts'], (p, signal) => api.suts(p, 1, '', signal, 20), {
    enabled: ready,
  });
  const tasks = useProjectQuery(
    ['onboarding-tasks'],
    (p, signal) => api.tasks(p, 1, '', signal, 20),
    { enabled: ready },
  );

  if (!ready || datasets.isPending || suts.isPending || tasks.isPending) {
    return null;
  }
  const hasPublishedVersion = !!versions.data?.items.some((item) => item.status === 'PUBLISHED');
  const steps = buildOnboardingSteps({
    datasetCount: datasets.data?.total ?? 0,
    versionCount: versions.data?.total ?? 0,
    hasPublishedVersion,
    sutCount: suts.data?.total ?? 0,
    taskCount: tasks.data?.total ?? 0,
  });
  const allDone = steps.every((step) => step.done);

  if (allDone && !expanded) {
    return (
      <div className="onboarding-collapsed">
        <CheckCircle2 size={16} aria-hidden="true" />
        <span>三步上线已完成</span>
        <button type="button" onClick={() => setExpanded(true)}>
          查看上线检查
        </button>
      </div>
    );
  }

  return (
    <section className="panel onboarding" aria-label="三步上线检查">
      <div className="section-heading">
        <div>
          <h2>三步上线</h2>
          <p>检查范围：发布状态以最近一个数据集为准</p>
        </div>
        {allDone && (
          <button type="button" className="onboarding-collapse" onClick={() => setExpanded(false)}>
            收起 <ChevronUp size={14} aria-hidden="true" />
          </button>
        )}
      </div>
      <ol className="onboarding-steps">
        {steps.map((step, index) => (
          <li key={step.key} className={step.done ? 'onboarding-step done' : 'onboarding-step'}>
            <span className="onboarding-index" aria-hidden="true">
              {step.done ? <CheckCircle2 size={18} /> : <Circle size={18} />}
            </span>
            <div className="onboarding-copy">
              <strong>
                {index + 1}. {step.title}
                {step.done && <span className="sr-only">（已完成）</span>}
              </strong>
              <p>{step.detail}</p>
            </div>
            <Link to={step.action.to} className="onboarding-action">
              {step.action.label}
              <ChevronDown size={14} aria-hidden="true" />
            </Link>
          </li>
        ))}
      </ol>
      {allDone && <p className="onboarding-note">三步均已完成，后续可在各模块持续迭代。</p>}
    </section>
  );
}
