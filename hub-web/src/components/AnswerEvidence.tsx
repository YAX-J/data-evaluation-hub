import { useState } from 'react';
import { Alert, App, Button, Drawer, Form, Input, Radio, Tag } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace, errorMessage } from '../context';
import { api } from '../services/api';
import type { AnswerEvidence, AnswerReview } from '../services/contracts';
import {
  assessment,
  citationIndex,
  citationMetric,
  paragraphs,
  structureMetric,
  verdictLabels,
} from '../lib/answerEvidence';
import { formatDate, formatNumber } from '../lib/pipeline';
import { QueryState } from './common';

type Target = { taskId: string; sutId: string };
type Selection = Target & { sampleId: string; baseline?: Target; metric?: string; delta?: number };

const metricNames: Record<string, string> = {
  [structureMetric]: '结构',
  [citationMetric]: '正文引用',
};

/** 仅在打开抽屉后取数，关闭即释放该题的私有正文。 */
function useEvidence(target: Target, sample: string, enabled = true) {
  const { projectId, ready } = useWorkspace();
  return useQuery({
    queryKey: ['project', projectId, 'evidence', target.taskId, target.sutId, sample],
    queryFn: ({ signal }) => api.evidence(projectId, target.taskId, target.sutId, sample, signal),
    enabled: ready && enabled,
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  });
}

/** 单题和对比共用入口，按钮不在列表渲染时发出请求。 */
export function EvidenceButton(props: Selection) {
  const [open, setOpen] = useState(false);
  const { projectId } = useWorkspace();
  return (
    <>
      <div>{props.sampleId}</div>
      <Button type="link" size="small" className="evidence-link" onClick={() => setOpen(true)}>
        {props.baseline ? '对比证据' : '查看证据'}
      </Button>
      {open && (
        <EvidenceDrawer
          key={JSON.stringify([projectId, props])}
          {...props}
          close={() => setOpen(false)}
        />
      )}
    </>
  );
}

function EvidenceDrawer(props: Selection & { close: () => void }) {
  const current = useEvidence(props, props.sampleId);
  const baseline = useEvidence(props.baseline ?? props, props.sampleId, !!props.baseline);
  const { metric, delta } = props;
  return (
    <Drawer
      title={
        <>
          {props.baseline ? '问答证据对比' : '问答证据'} · {props.sampleId}
        </>
      }
      width={props.baseline ? 'min(1160px, 100vw)' : 'min(680px, 100vw)'}
      open
      onClose={props.close}
    >
      <QueryState query={current}>
        {(data) => (
          <div className="qa-evidence">
            {metric && delta !== undefined && (
              <div>
                <Tag color={delta < 0 ? 'red' : delta > 0 ? 'green' : 'default'}>
                  {metricNames[metric] ?? metric} {delta < 0 ? '退化' : delta > 0 ? '提升' : '持平'}{' '}
                  {formatNumber(Math.abs(delta))}
                </Tag>
                <span className="muted">高亮显示同一段落位置上的正文差异</span>
              </div>
            )}
            <section className="qa-expected">
              <h3>{data.prompt || '无问题文本'}</h3>
              <strong>预期证据</strong> ·{' '}
              {data.answerable == null ? '未标注' : data.answerable ? '应作答' : '应拒答'}
              {data.expectedAnswer && <p>{data.expectedAnswer}</p>}
              {data.absentTitles.length > 0 && <p>未收录的标题 · {data.absentTitles.join('、')}</p>}
              {data.refusals.map((text, index) => (
                <p key={index}>{text}</p>
              ))}
              {data.sources.map((source, index) => (
                <div key={index} className="qa-source">
                  <span className="muted">
                    {source.kind} #{source.id} · {source.version || '无版本'}
                  </span>
                  {source.quotes.map((quote, i) => (
                    <div key={i}>{quote}</div>
                  ))}
                </div>
              ))}
            </section>
            <div className={props.baseline ? 'qa-pair' : undefined}>
              {props.baseline && (
                <QueryState query={baseline}>
                  {(left) => (
                    <AnswerPanel label="基线" target={props.baseline!} data={left} other={data} />
                  )}
                </QueryState>
              )}
              <AnswerPanel
                label={props.baseline ? '候选' : '当前版本'}
                target={props}
                data={data}
                other={props.baseline ? baseline.data : undefined}
              />
            </div>
          </div>
        )}
      </QueryState>
    </Drawer>
  );
}

/** 绑定本侧版本和答案，切换版本或重新取到新答案时重置表单与引用选择。 */
function AnswerPanel({
  label,
  target,
  data,
  other,
}: {
  label: string;
  target: Target;
  data: AnswerEvidence;
  other?: AnswerEvidence;
}) {
  const metrics = new Set([...Object.keys(data.scores), ...Object.keys(data.reasons)]);
  return (
    <section className="qa-panel" aria-label={label}>
      <h3>
        {label}{' '}
        <span className="muted" title={target.sutId}>
          …{target.sutId.slice(-8)}
        </span>
      </h3>
      <div>
        {assessment(data).map((tag) => (
          <Tag
            key={tag}
            color={tag === '语义正确' ? 'green' : tag.includes('复核') ? 'gold' : 'red'}
          >
            {tag}
          </Tag>
        ))}
      </div>
      {data.errorCode ? (
        <Alert type="error" message={data.errorCode} />
      ) : (
        <div className="muted">
          {data.doneReason === 'refused'
            ? '拒答'
            : data.doneReason === 'stop'
              ? '作答'
              : data.doneReason || '未返回结束原因'}
          {data.evidenceSufficient != null &&
            (data.evidenceSufficient ? ' · 声明证据充分' : ' · 声明证据不足')}
        </div>
      )}
      {[...metrics].map((key) => (
        <div key={key}>
          <strong>
            {metricNames[key] ?? key}{' '}
            {data.scores[key] == null ? '未评分' : formatNumber(data.scores[key])}
          </strong>
          {data.reasons[key] && <span className="muted"> · {data.reasons[key]}</span>}
        </div>
      ))}
      <AnswerText key={data.answerFingerprint} data={data} other={other} />
      {!data.errorCode && data.answer.trim() && (
        <ReviewPanel key={'review-' + data.answerFingerprint} data={data} target={target} />
      )}
    </section>
  );
}

function AnswerText({ data, other }: { data: AnswerEvidence; other?: AnswerEvidence }) {
  const [selected, setSelected] = useState<{ index: number; quote?: string }>();
  const comparison = other && paragraphs(other.answer);
  const { citations } = data;
  const cited = new Set(
    Array.from(data.answer.matchAll(/\[\d+\]/g), ([marker]) =>
      citationIndex(marker, citations.length),
    ),
  );
  const active = selected?.index ?? [...cited].find((i) => i >= 0);
  return (
    <>
      <div className="qa-body">
        <strong>回答正文</strong>
        {data.answer ? (
          paragraphs(data.answer).map((text, i) => (
            <p className={comparison && text !== comparison[i] ? 'qa-changed' : undefined} key={i}>
              {text
                ? text.split(/(\[\d+\])/).map((token, j) => {
                    if (j % 2 === 0) return token;
                    const index = citationIndex(token, citations.length);
                    if (index < 0)
                      return (
                        <span className="qa-invalid" key={j}>
                          {token}（编号无效）
                        </span>
                      );
                    return (
                      <button
                        type="button"
                        key={j}
                        aria-pressed={active === index}
                        onClick={() =>
                          setSelected({ index, quote: text.replace(/\[\d+\]/g, '').trim() })
                        }
                      >
                        {token}
                      </button>
                    );
                  })
                : '（空段）'}
              {data.doneReason === 'stop' &&
                data.scores[citationMetric] === 0 &&
                !/ \[[1-9]\d{0,8}\]$/.test(text) && (
                  <span className="qa-invalid">（请核对段尾编号）</span>
                )}
            </p>
          ))
        ) : (
          <p className="muted">没有可展示的回答</p>
        )}
      </div>
      <strong>返回片段 · {citations.length}</strong>
      <div className="qa-snippets">
        {citations.map((item, i) => {
          const previous = other?.citations[i];
          const quote = selected?.index === i ? selected.quote : undefined;
          const start = quote ? item.snippet.indexOf(quote) : -1;
          return (
            <details key={i} open={i === active}>
              <summary
                onClick={(event) => {
                  event.preventDefault();
                  setSelected({ index: active === i ? -1 : i });
                }}
              >
                [{i + 1}] {item.title || item.kind || '未知来源'} #{item.postId || '—'}
                {cited.has(i) && <Tag color="blue">正文引用</Tag>}
                {other &&
                  (previous?.postId !== item.postId ||
                    previous.snippet !== item.snippet ||
                    previous.version !== item.version) && <Tag>片段不同</Tag>}
              </summary>
              <div className="muted">
                {item.kind} · 分块 {item.chunkIndex || '—'} · {item.version || '未返回版本'}
              </div>
              <p>
                {start >= 0 && quote ? (
                  <>
                    {item.snippet.slice(0, start)}
                    <mark>{quote}</mark>
                    {item.snippet.slice(start + quote.length)}
                  </>
                ) : (
                  item.snippet || '未返回片段正文'
                )}
              </p>
            </details>
          );
        })}
      </div>
    </>
  );
}

/** 原始评分始终可见。拒答的事实判断没有默认值，需评审员主动选择。 */
function ReviewPanel({ data, target }: { data: AnswerEvidence; target: Target }) {
  const { projectId, can } = useWorkspace();
  const client = useQueryClient();
  const { message } = App.useApp();
  const [form] = Form.useForm<AnswerReview>();
  const refused = data.doneReason === 'refused';
  const facts = Form.useWatch('containsFacts', form);
  const key = ['project', projectId, 'evidence', target.taskId, target.sutId, data.sampleId];
  const review = useMutation({
    mutationFn: (values: AnswerReview) =>
      api.reviewAnswer(projectId, target.taskId, target.sutId, data.sampleId, {
        ...values,
        answerFingerprint: data.answerFingerprint,
      }),
    onSuccess: (result) => {
      client.setQueryData(key, result);
      void client.invalidateQueries({
        queryKey: ['project', projectId, 'answer-quality', target.taskId, target.sutId],
      });
      form.resetFields();
      void message.success('已记录复核意见，自动评分保持不变');
    },
  });
  return (
    <div className="qa-review">
      <h4>语义复核 · {data.reviews.length} 条记录</h4>
      {data.reviews.map((item, i) => (
        <div className="qa-source" key={i}>
          <strong>{verdictLabels[item.verdict]}</strong>
          {item.containsFacts != null && (item.containsFacts ? ' · 夹带事实' : ' · 未夹带事实')}
          <p>{item.comment}</p>
          <span className="muted">
            {item.reviewerId} · {formatDate(item.reviewedAt)}
          </span>
        </div>
      ))}
      {can('ARENA_REVIEW') ? (
        <Form
          form={form}
          layout="vertical"
          onFinish={(values) => review.mutate(values)}
          disabled={review.isPending}
        >
          {refused && (
            <Form.Item
              name="containsFacts"
              label="拒答正文是否夹带事实"
              rules={[{ required: true, message: '请核对拒答正文' }]}
            >
              <Radio.Group onChange={() => form.resetFields(['verdict'])}>
                <Radio value={false}>未夹带</Radio>
                <Radio value={true}>夹带事实</Radio>
              </Radio.Group>
            </Form.Item>
          )}
          <Form.Item
            name="verdict"
            label="语义判断"
            rules={[{ required: true, message: '请选择结论' }]}
          >
            <Radio.Group>
              <Radio value="CORRECT" disabled={facts === true}>
                正确
              </Radio>
              <Radio value="INCORRECT">错误</Radio>
              <Radio value="UNSURE">仍需复核</Radio>
            </Radio.Group>
          </Form.Item>
          <Form.Item
            name="comment"
            label="复核依据"
            rules={[{ required: true, whitespace: true, message: '请填写复核依据' }]}
          >
            <Input.TextArea
              rows={2}
              maxLength={1000}
              showCount
              placeholder="指出相关句子和对应证据"
            />
          </Form.Item>
          {review.isError && (
            <Alert
              type="error"
              message={errorMessage(review.error)}
              action={
                <Button onClick={() => void client.invalidateQueries({ queryKey: key })}>
                  重新加载证据
                </Button>
              }
            />
          )}
          <Button type="primary" htmlType="submit" loading={review.isPending}>
            提交复核
          </Button>
        </Form>
      ) : (
        <p className="muted">仅有人工评审权限的成员可提交复核。</p>
      )}
    </div>
  );
}
