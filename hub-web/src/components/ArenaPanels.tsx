import { useState } from 'react';
import { Alert, App, Button, Form, Modal, Select, Table, Tag } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import { QueryState } from '../components/common';
import { formatDate } from '../lib/pipeline';
import type { ArenaQueueItem, ArenaResult } from '../services/contracts';

const outcomeNames = {
  FIRST: '第一个版本胜出',
  SECOND: '第二个版本胜出',
  TIE: '质量相当',
  BOTH_BAD: '两个版本都不好',
} as const;

function stateLabel(state: ArenaQueueItem['state']) {
  if (state === 'REVIEW') {
    return <Tag color="gold">待仲裁</Tag>;
  } else if (state === 'CLOSED') {
    return <Tag color="green">已封箱</Tag>;
  } else {
    return <Tag>进行中</Tag>;
  }
}

/**
 * 盲测生命周期面板：展示匿名仲裁队列、手动结项、封箱结果和 Kappa 校准。
 * 仅调用后端已存在的只读/结项接口，不提供伪造的写入能力。
 */
export function ArenaQueuePanel({ evaluationId }: { evaluationId: string }) {
  const { projectId, can } = useWorkspace();
  const { message } = App.useApp();
  const client = useQueryClient();
  const canManage = can('EVAL_WRITE');
  const queue = useProjectQuery(
    ['arena-queue', evaluationId],
    (p, signal) => api.arenaQueue(p, evaluationId, signal),
    { enabled: canManage },
  );
  const calibration = useProjectQuery(
    ['arena-calibration', evaluationId],
    (p, signal) => api.arenaCalibration(p, evaluationId, signal),
    { enabled: canManage },
  );
  const [closeTarget, setCloseTarget] = useState<ArenaQueueItem>();
  const [outcome, setOutcome] = useState<keyof typeof outcomeNames>('TIE');
  const [result, setResult] = useState<ArenaResult>();
  const [resultOpen, setResultOpen] = useState(false);
  const close = useMutation({
    mutationFn: () => api.arenaClose(projectId, closeTarget!.id, outcome),
    onSuccess: (value) => {
      setCloseTarget(undefined);
      setResult(value);
      setResultOpen(true);
      void message.success('仲裁已封箱');
      void queue.refetch();
      void calibration.refetch();
      void client.invalidateQueries({ queryKey: ['project', projectId, 'arena'] });
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  const readResult = useMutation({
    mutationFn: (pairId: string) => api.arenaResult(projectId, pairId),
    onSuccess: (value) => {
      setResult(value);
      setResultOpen(true);
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  const items = queue.data || [];
  const now = Date.now();
  const kappa = calibration.data?.kappa;
  const pending = items.filter(
    (item) =>
      item.state === 'REVIEW' || (item.state === 'OPEN' && Date.parse(item.expiresAt) <= now),
  );
  const closed = items.filter((item) => item.state === 'CLOSED');
  const columns = [
    { title: '盲测对比', dataIndex: 'id' },
    {
      title: '状态',
      dataIndex: 'state',
      render: (state: ArenaQueueItem['state']) => stateLabel(state),
    },
    { title: '票数', dataIndex: 'votes' },
    { title: '过期时间', dataIndex: 'expiresAt', render: formatDate },
    {
      title: '操作',
      render: (_: unknown, row: ArenaQueueItem) => {
        if (row.state === 'CLOSED') {
          return (
            <Button
              type="link"
              loading={readResult.isPending && readResult.variables === row.id}
              onClick={() => readResult.mutate(row.id)}
            >
              查看结果
            </Button>
          );
        } else if (row.state === 'REVIEW' || Date.parse(row.expiresAt) <= now) {
          return (
            <Button
              type="link"
              disabled={!canManage}
              onClick={() => {
                setOutcome('TIE');
                setCloseTarget(row);
              }}
            >
              仲裁结项
            </Button>
          );
        } else {
          return <span className="muted">等待评审</span>;
        }
      },
    },
  ];
  return (
    <>
      {canManage && (
        <div className="section-heading">
          <h3>仲裁队列</h3>
          <Button
            size="small"
            loading={queue.isFetching || calibration.isFetching}
            onClick={() => {
              void queue.refetch();
              void calibration.refetch();
            }}
          >
            刷新
          </Button>
        </div>
      )}
      {!canManage ? (
        <Alert type="info" showIcon message="需要评测写入权限才能查看仲裁队列。" />
      ) : (
        <QueryState query={queue} empty={!items.length} emptyText="该评测暂未加入人工盲测">
          {() => (
            <>
              <div className="usage-grid">
                <div>
                  <span>待仲裁</span>
                  <strong>{pending.length}</strong>
                </div>
                <div>
                  <span>已封箱</span>
                  <strong>{closed.length}</strong>
                </div>
                <div>
                  <span>校准样本</span>
                  <strong>{calibration.data?.count ?? '—'}</strong>
                </div>
                <div>
                  <span>Cohen&apos;s Kappa</span>
                  <strong>{kappa == null ? '未提供' : kappa.toFixed(3)}</strong>
                </div>
              </div>
              {!calibration.data?.count && (
                <Alert
                  type="info"
                  showIcon
                  message="暂无同时具备自动裁判结果与人工共识的已封箱样本，Kappa 校准不可用。"
                />
              )}
              <div className="section-heading">
                <h3>待仲裁</h3>
              </div>
              <Table<ArenaQueueItem>
                rowKey="id"
                dataSource={pending}
                pagination={false}
                scroll={{ x: 'max-content' }}
                locale={{ emptyText: '暂无待仲裁对比' }}
                columns={columns}
              />
              <div className="section-heading">
                <h3>已封箱</h3>
              </div>
              <Table<ArenaQueueItem>
                rowKey="id"
                dataSource={closed}
                pagination={false}
                scroll={{ x: 'max-content' }}
                locale={{ emptyText: '暂无封箱结果' }}
                columns={columns}
              />
            </>
          )}
        </QueryState>
      )}
      <Modal
        open={!!closeTarget}
        title="仲裁并封箱"
        okText="确认封箱"
        cancelText="取消"
        confirmLoading={close.isPending}
        onCancel={() => setCloseTarget(undefined)}
        onOk={() => close.mutate()}
      >
        <p className="muted">
          盲测对比 {closeTarget?.id} 当前有 {closeTarget?.votes} 票。封箱后结果不可修改。
        </p>
        <Form layout="vertical">
          <Form.Item label="仲裁结论" required>
            <Select
              value={outcome}
              onChange={(value) => setOutcome(value)}
              options={Object.entries(outcomeNames).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
        </Form>
      </Modal>
      <Modal
        open={resultOpen}
        title="盲测封箱结果"
        footer={<Button onClick={() => setResultOpen(false)}>关闭</Button>}
        onCancel={() => setResultOpen(false)}
      >
        {result && (
          <>
            <p>
              第一个版本：<strong>{result.firstSutId}</strong>
            </p>
            <p>
              第二个版本：<strong>{result.secondSutId}</strong>
            </p>
            <p>
              最终结论：<Tag>{outcomeNames[result.outcome]}</Tag>
            </p>
            <p>
              票数 {result.votes} · 一致率 {(result.agreement * 100).toFixed(1)}% · 自动裁判{' '}
              {result.judgeOutcome || '未提供'}
            </p>
          </>
        )}
      </Modal>
    </>
  );
}
