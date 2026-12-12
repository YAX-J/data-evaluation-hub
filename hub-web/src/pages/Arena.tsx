import { useEffect, useState } from 'react';
import { Alert, App, Button, Input, Rate, Tag } from 'antd';
import { useMutation } from '@tanstack/react-query';
import { useSearchParams } from 'react-router-dom';
import { Check, Equal, RefreshCw, ThumbsDown } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import { EmptyState, PageHeader, QueryState } from '../components/common';
import { BlockedAction } from '../components/BlockedAction';
import { ArenaQueuePanel } from '../components/ArenaPanels';
import { ResourceSelect } from '../components/ResourceSelect';
import { arenaLabels } from '../lib/labels';
import type { z } from 'zod';
import type { voteSchema } from '../services/contracts';

export default function Arena() {
  const { projectId, can } = useWorkspace();
  const { message } = App.useApp();
  const [searchParams, setSearchParams] = useSearchParams();
  const [evaluationId, setEvaluationId] = useState(searchParams.get('evaluationId') || undefined);
  const query = useProjectQuery(['arena'], api.arena, { enabled: can('ARENA_REVIEW') });
  const [preference, setPreference] = useState<z.infer<typeof voteSchema>['preference']>();
  const [reason, setReason] = useState('');
  const [scores, setScores] = useState<Record<string, number>>({});
  /** 本次会话已提交的评审数；后端未提供剩余量，页面不估算。 */
  const [completed, setCompleted] = useState(0);
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    setPreference(undefined);
    setReason('');
    setScores({});
  }, [query.data?.id]);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  const expired = !!query.data && Date.parse(query.data.expiresAt) <= now;
  const mutation = useMutation({
    mutationFn: () =>
      api.vote(projectId, query.data!.id, { preference: preference!, reason, scores }),
    onSuccess: async () => {
      void message.success('评审已提交');
      setCompleted((value) => value + 1);
      setPreference(undefined);
      setReason('');
      setScores({});
      await query.refetch();
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <>
      <PageHeader
        title="人工盲测"
        description={`隐藏模型身份，独立判断回答质量；本次会话已完成 ${completed} 条（剩余量暂未提供）。`}
        action={
          <Button
            icon={<RefreshCw size={15} />}
            disabled={!can('ARENA_REVIEW') || mutation.isPending}
            loading={query.isFetching}
            onClick={() => void query.refetch()}
          >
            获取待评样本
          </Button>
        }
      />
      {!can('ARENA_REVIEW') ? (
        <Alert
          type="info"
          showIcon
          message="需要人工评审权限"
          description="请联系项目管理员分配 ARENA_REVIEW 权限。"
        />
      ) : (
        <QueryState query={query}>
          {(pair) =>
            !pair ? (
              <section className="panel">
                <EmptyState
                  title="当前没有待评样本"
                  description="点击右上角「获取待评样本」刷新队列；有新的待评样本时即可开始评审。"
                />
              </section>
            ) : (
              <>
                <section className="panel arena-prompt">
                  <div className="section-heading">
                    <h2>评审问题</h2>
                    <span className="muted">匿名 A / B 对比</span>
                  </div>
                  <pre>{pair.prompt}</pre>
                </section>
                <div className="arena-grid">
                  {[
                    { label: '回答 A', content: pair.left, value: 'LEFT' as const },
                    { label: '回答 B', content: pair.right, value: 'RIGHT' as const },
                  ].map((answer) => (
                    <section
                      className={`panel arena-answer${preference === answer.value ? ' chosen' : ''}`}
                      key={answer.value}
                    >
                      <div className="section-heading">
                        <h2>{answer.label}</h2>
                        <span className="anonymous-label">匿名回答</span>
                      </div>
                      <pre>{answer.content}</pre>
                      <Button
                        block
                        type={preference === answer.value ? 'primary' : 'default'}
                        icon={preference === answer.value ? <Check size={16} /> : undefined}
                        disabled={expired || mutation.isPending}
                        onClick={() => setPreference(answer.value)}
                      >
                        选择{answer.label}
                      </Button>
                    </section>
                  ))}
                </div>
                <section className="panel">
                  <div className="arena-alternatives">
                    <Button
                      icon={<Equal size={16} />}
                      type={preference === 'TIE' ? 'primary' : 'default'}
                      onClick={() => setPreference('TIE')}
                      disabled={expired || mutation.isPending}
                    >
                      质量相当
                    </Button>
                    <Button
                      icon={<ThumbsDown size={16} />}
                      danger={preference === 'BOTH_BAD'}
                      onClick={() => setPreference('BOTH_BAD')}
                      disabled={expired || mutation.isPending}
                    >
                      两个回答都不好
                    </Button>
                  </div>
                  {pair.dimensions.length > 0 && (
                    <div className="dimension-ratings">
                      {pair.dimensions.map((dimension) => {
                        const missing = !scores[dimension];
                        return (
                          <div
                            key={dimension}
                            className={
                              missing ? 'dimension-item dimension-missing' : 'dimension-item'
                            }
                          >
                            <span>
                              {dimension}
                              <span className="dimension-required" aria-hidden="true">
                                *
                              </span>
                              <span className="sr-only">（必填）</span>
                            </span>
                            <Rate
                              value={scores[dimension]}
                              onChange={(value) =>
                                setScores((current) => ({ ...current, [dimension]: value }))
                              }
                              disabled={expired || mutation.isPending}
                            />
                          </div>
                        );
                      })}
                    </div>
                  )}
                  <label className="field-label" htmlFor="review-reason">
                    评审说明
                  </label>
                  <Input.TextArea
                    id="review-reason"
                    value={reason}
                    onChange={(event) => setReason(event.target.value)}
                    rows={3}
                    maxLength={4000}
                    placeholder="补充偏好依据与问题归因（可选）"
                    disabled={mutation.isPending}
                  />
                  {expired && (
                    <Alert
                      className="error-panel"
                      type="warning"
                      message="样本评审时间已过期，请获取新的待评样本。"
                    />
                  )}
                  <div className="form-footer">
                    <span className="muted">
                      回答顺序已随机分配；跳过不会产生评审记录，提交后获取下一条。
                    </span>
                    <div className="inline-actions">
                      <Button
                        disabled={mutation.isPending}
                        onClick={() => {
                          setPreference(undefined);
                          setScores({});
                          setReason('');
                          void query.refetch();
                          void message.info('已跳过这条，未产生评审记录');
                        }}
                      >
                        跳过这条
                      </Button>
                      <BlockedAction
                        disabled={
                          !preference ||
                          expired ||
                          pair.dimensions.some((dimension) => !scores[dimension])
                        }
                        reasons={[
                          {
                            ok: !!preference,
                            text: '请选择偏好结果（A 更好 / 质量相当 / B 更好）',
                          },
                          { ok: !expired, text: '样本评审时间已过期，请获取新的待评样本' },
                          {
                            ok: !pair.dimensions.some((dimension) => !scores[dimension]),
                            text: `还需评分：${pair.dimensions
                              .filter((dimension) => !scores[dimension])
                              .join('、')}`,
                          },
                        ]}
                      >
                        <Button
                          type="primary"
                          loading={mutation.isPending}
                          disabled={
                            !preference ||
                            expired ||
                            pair.dimensions.some((dimension) => !scores[dimension])
                          }
                          onClick={() => mutation.mutate()}
                        >
                          提交评审
                        </Button>
                      </BlockedAction>
                    </div>
                  </div>
                </section>
              </>
            )
          }
        </QueryState>
      )}
      {can('EVAL_WRITE') && (
        <section className="panel">
          <div className="section-heading">
            <div>
              <h2>{arenaLabels.batch}</h2>
              <p>选择已完成评测任务，查看待仲裁对比、手动结项与 Kappa 校准。</p>
            </div>
            <Tag>匿名工作项</Tag>
          </div>
          <div className="chart-toolbar">
            <label htmlFor="arena-evaluation">来源评测任务</label>
            <ResourceSelect
              id="arena-evaluation"
              kind="tasks"
              completedOnly
              value={evaluationId}
              onChange={(value) => {
                const next = value || undefined;
                setEvaluationId(next);
                const params = new URLSearchParams(searchParams);
                if (next) {
                  params.set('evaluationId', next);
                } else {
                  params.delete('evaluationId');
                }
                setSearchParams(params, { replace: true });
              }}
              style={{ minWidth: 280 }}
            />
          </div>
          {evaluationId ? (
            <ArenaQueuePanel evaluationId={evaluationId} />
          ) : (
            <EmptyState
              title="选择评测任务后查看盲测批次"
              description="待仲裁列表、封箱结果和 Cohen's Kappa 均来自后端真实数据。"
            />
          )}
        </section>
      )}
    </>
  );
}
