import { useState } from 'react';
import { Alert, Select, Table, Tag } from 'antd';
import type { EChartsOption } from 'echarts';
import { useProjectQuery } from '../context';
import { api } from '../services/api';
import { Chart, QueryState } from './common';
import { formatDate } from '../lib/pipeline';

/** 以实际评测时间为横轴，避免不等间隔发布产生等距错觉。 */
export function SuiteTrends({ suiteId }: { suiteId: string }) {
  const [days, setDays] = useState(30);
  const [selected, setSelected] = useState<string>();
  const query = useProjectQuery(['suite-trends', suiteId, days], (p, signal) =>
    api.trends(p, suiteId, days, signal),
  );
  const rows = query.data ?? [];
  const names = [...new Set(rows.map((row) => row.metric))];
  const metric = selected && names.includes(selected) ? selected : names[0];
  const points = rows.filter((row) => row.metric === metric);
  const option: EChartsOption = {
    tooltip: { trigger: 'axis', renderMode: 'richText' },
    legend: { type: 'scroll' },
    grid: { left: 58, right: 32, bottom: 50 },
    xAxis: { type: 'time' },
    yAxis: { type: 'value', scale: true },
    series: [...new Set(points.map((row) => row.sutId))].map((sut) => ({
      name: sut,
      type: 'line' as const,
      showSymbol: true,
      data: points
        .filter((row) => row.sutId === sut && row.value != null)
        .map((row) => ({
          value: [Date.parse(row.createdAt), row.value!],
          symbolSize: row.gateStatus === 'FAIL' ? 13 : 6,
          itemStyle: row.gateStatus === 'FAIL' ? { color: '#cf1322' } : undefined,
        })),
    })),
  };
  return (
    <section className="panel">
      <div className="section-heading">
        <h2>套件趋势</h2>
        <div className="chart-toolbar">
          <Select
            aria-label="趋势指标"
            value={metric}
            onChange={setSelected}
            options={names.map((value) => ({ value }))}
          />
          <Select
            aria-label="趋势窗口"
            value={days}
            onChange={setDays}
            options={[7, 30, 90, 365].map((value) => ({ value, label: '近' + value + '天' }))}
          />
        </div>
      </div>
      <QueryState query={query} empty={rows.length === 0}>
        {() => (
          <>
            <p className="muted">红点表示门禁阻断。仅统计已完成评测。</p>
            <Chart option={option} label="评测指标时间趋势" height={280} />
            <Table
              size="small"
              dataSource={[...points].reverse()}
              rowKey={(row) => JSON.stringify([row.taskId, row.sutId])}
              pagination={{ pageSize: 5, showSizeChanger: false }}
              scroll={{ x: 740 }}
              columns={[
                { title: '评测时间', dataIndex: 'createdAt', render: formatDate },
                { title: '被测版本', dataIndex: 'sutId' },
                { title: '均值', dataIndex: 'value', render: (value) => value?.toFixed(4) ?? '—' },
                {
                  title: '95% 置信区间',
                  render: (_, r) =>
                    r.ciLow == null || r.ciHigh == null
                      ? '—'
                      : r.ciLow.toFixed(4) + ' – ' + r.ciHigh.toFixed(4),
                },
                {
                  title: 'P95 (ms)',
                  dataIndex: 'p95',
                  render: (value) => value?.toFixed(1) ?? '—',
                },
                {
                  title: '单样本成本',
                  render: (_, r) =>
                    r.costPerPrediction == null
                      ? '—'
                      : r.costPerPrediction.toPrecision(4) + ' ' + (r.currency ?? ''),
                },
                {
                  title: '门禁',
                  render: (_, r) =>
                    r.gateStatus ? (
                      <Tag
                        color={
                          r.gateStatus === 'FAIL'
                            ? 'red'
                            : r.gateStatus === 'PASS'
                              ? 'green'
                              : 'gold'
                        }
                      >
                        {r.gateStatus}
                      </Tag>
                    ) : (
                      '—'
                    ),
                },
              ]}
            />
          </>
        )}
      </QueryState>
    </section>
  );
}

/** 标签可重叠，各分片独立计算置信区间。 */
export function SliceTable({ taskId }: { taskId: string }) {
  const query = useProjectQuery(['report-slices', taskId], (p, signal) =>
    api.slices(p, taskId, signal),
  );
  if (query.isError) return <Alert type="warning" message="标签分片暂不可用" />;
  if (!query.data?.length) return null;
  return (
    <section className="panel">
      <h2>标签分片</h2>
      <Table
        dataSource={query.data}
        size="small"
        rowKey={(r) => JSON.stringify([r.sutId, r.tag, r.metric])}
        pagination={{ pageSize: 10 }}
        scroll={{ x: 640 }}
        columns={[
          { title: '标签', dataIndex: 'tag' },
          { title: '被测版本', dataIndex: 'sutId' },
          { title: '指标', dataIndex: 'metric' },
          { title: '样本数', dataIndex: 'sampleCount' },
          { title: '均值', dataIndex: 'mean', render: (value) => value.toFixed(4) },
          {
            title: '95% 置信区间',
            render: (_, r) =>
              r.ciLow == null || r.ciHigh == null
                ? '—'
                : r.ciLow.toFixed(4) + ' – ' + r.ciHigh.toFixed(4),
          },
        ]}
      />
    </section>
  );
}
