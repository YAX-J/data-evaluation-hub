import { useState } from 'react';
import { Button, Descriptions, Form, Input, Select } from 'antd';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import { CreateModal, EmptyState, JsonView, QueryState } from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';

/** 管理已发布快照的分支和标签，移动分支时提交当前绑定以防覆盖并发修改。 */
export function DatasetReferences({ datasetId }: { datasetId: string }) {
  const { projectId, can } = useWorkspace();
  const [open, setOpen] = useState(false);
  const query = useProjectQuery(['dataset-refs', datasetId], (p, signal) =>
    api.datasetRefs(p, datasetId, signal),
  );
  return (
    <>
      <Button disabled={!can('DATASET_WRITE') || !query.data} onClick={() => setOpen(true)}>
        绑定分支或标签
      </Button>
      <QueryState query={query}>
        {(refs) =>
          refs.length ? (
            <Descriptions
              column={1}
              items={refs.map((ref) => ({
                key: `${ref.kind}/${ref.name}`,
                label: `${ref.kind === 'BRANCH' ? '分支' : '标签'} ${ref.name}`,
                children: <code>{ref.versionId}</code>,
              }))}
            />
          ) : (
            <EmptyState
              title="暂无分支或标签"
              description="可绑定已发布版本；标签绑定后不可移动。"
            />
          )
        }
      </QueryState>
      <CreateModal<
        { kind: 'BRANCH' | 'TAG'; name: string; versionId: string },
        Awaited<ReturnType<typeof api.bindDatasetRef>>
      >
        open={open}
        onClose={() => setOpen(false)}
        title="绑定分支或标签"
        submitText="保存绑定"
        initialValues={{ kind: 'BRANCH' }}
        mutation={(values) => {
          const prior = query.data?.find(
            (ref) => ref.kind === values.kind && ref.name === values.name,
          );
          return api.bindDatasetRef(projectId, datasetId, values.kind, {
            name: values.name,
            versionId: values.versionId,
            expectedVersionId: prior?.versionId,
          });
        }}
      >
        <Form.Item name="kind" label="类型" rules={[{ required: true }]}>
          <Select
            options={[
              { value: 'BRANCH', label: '分支（可移动）' },
              { value: 'TAG', label: '标签（不可移动）' },
            ]}
          />
        </Form.Item>
        <Form.Item
          name="name"
          label="名称"
          rules={[{ required: true, pattern: /^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/ }]}
        >
          <Input placeholder="字母、数字、点、下划线或短横线" />
        </Form.Item>
        <Form.Item name="versionId" label="已发布版本" rules={[{ required: true }]}>
          <ResourceSelect kind="versions" datasetId={datasetId} placeholder="搜索版本号并选择" />
        </Form.Item>
      </CreateModal>
    </>
  );
}

/** 比较两个完整样本目录，只有提交真实版本后才请求差异统计。 */
export function DatasetDifference({ datasetId }: { datasetId: string }) {
  const [selection, setSelection] = useState<{ from: string; to: string }>();
  const query = useProjectQuery(
    ['dataset-diff', datasetId, selection],
    (p, signal) => api.datasetDiff(p, datasetId, selection!.from, selection!.to, signal),
    { enabled: !!selection },
  );
  return (
    <>
      <Form
        layout="inline"
        onFinish={(values: { from: string; to: string }) => setSelection(values)}
      >
        <Form.Item name="from" label="原版本" rules={[{ required: true }]}>
          <ResourceSelect kind="versions" datasetId={datasetId} placeholder="选择原版本" />
        </Form.Item>
        <Form.Item name="to" label="目标版本" rules={[{ required: true }]}>
          <ResourceSelect kind="versions" datasetId={datasetId} placeholder="选择目标版本" />
        </Form.Item>
        <Button htmlType="submit" loading={query.isFetching}>
          比较版本
        </Button>
      </Form>
      {selection && (
        <QueryState query={query}>
          {(diff) => (
            <JsonView
              value={{
                新增: diff.added,
                删除: diff.removed,
                改变: diff.changed,
                不变: diff.unchanged,
              }}
            />
          )}
        </QueryState>
      )}
    </>
  );
}
