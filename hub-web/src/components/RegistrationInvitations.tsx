import { Button, Form, Input, Modal, Typography } from 'antd';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../services/api';
import { formatDate } from '../lib/pipeline';
import { ErrorPanel } from './common';

/** 签发并一次性展示邀请码，关闭后清除当前结果。 */
export function RegistrationInvitations() {
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<{ email: string }>();
  const { data: enabled } = useQuery({
    queryKey: ['registration-enabled'],
    queryFn: ({ signal }) => api.registrationEnabled(signal),
  });
  const issuance = useMutation({ mutationFn: api.issueRegistrationInvite, gcTime: 0 });
  const close = () => {
    if (issuance.isPending) {
      return;
    }
    issuance.reset();
    setOpen(false);
  };
  if (!enabled) {
    return null;
  }
  return (
    <>
      <Button onClick={() => setOpen(true)}>签发注册邀请</Button>
      <Modal
        open={open}
        title="签发注册邀请"
        destroyOnHidden
        onCancel={close}
        closable={!issuance.isPending}
        maskClosable={!issuance.isPending}
        footer={
          issuance.data ? (
            <Button onClick={close}>完成</Button>
          ) : (
            <Button type="primary" loading={issuance.isPending} onClick={() => form.submit()}>
              签发邀请码
            </Button>
          )
        }
      >
        {issuance.data ? (
          <>
            <p>请通过组织可信渠道将邀请码交给 {issuance.data.email} 的持有者。</p>
            <p>有效期至 {formatDate(issuance.data.expiresAt)}，使用后失效。</p>
            <Typography.Paragraph copyable code>
              {issuance.data.code}
            </Typography.Paragraph>
          </>
        ) : (
          <Form
            form={form}
            layout="vertical"
            preserve={false}
            onFinish={(values) => issuance.mutate(values)}
            disabled={issuance.isPending}
          >
            <Form.Item
              name="email"
              label="已核对的组织邮箱"
              rules={[{ required: true, type: 'email', max: 200 }]}
            >
              <Input type="email" autoComplete="off" />
            </Form.Item>
            {issuance.error && <ErrorPanel title="签发失败" error={issuance.error} />}
          </Form>
        )}
      </Modal>
    </>
  );
}
