import { Alert, App as AntApp, Button, Form, Input } from 'antd';
import { useMutation } from '@tanstack/react-query';
import { errorMessage } from '../context';
import { api } from '../services/api';
import { ApiError } from '../services/http';

type Fields = Parameters<typeof api.register>[0] & { confirmation: string };

/** 创建普通账号，成功后把登录名交回登录表单。 */
export function RegistrationForm({ onBack }: { onBack: (username?: string) => void }) {
  const { message } = AntApp.useApp();
  const [form] = Form.useForm<Fields>();
  const registration = useMutation({
    mutationFn: api.register,
    gcTime: 0,
    onSuccess: (_, { username }) => {
      form.resetFields();
      void message.success('账号已确认，请登录');
      onBack(username);
    },
  });

  return (
    <>
      {registration.isError && (
        <Alert
          type="error"
          showIcon
          className="login-alert"
          message="注册失败"
          description={
            registration.error instanceof ApiError && [403, 409].includes(registration.error.status)
              ? registration.error.message
              : errorMessage(registration.error)
          }
        />
      )}
      <Form
        form={form}
        layout="vertical"
        requiredMark={false}
        onFinish={({ username, name, email, password, invitationCode }) =>
          registration.mutate({ username, name, email, password, invitationCode })
        }
        disabled={registration.isPending}
      >
        <Form.Item
          name="username"
          label="账号"
          rules={[
            { required: true, message: '请输入账号' },
            {
              pattern: /^[A-Za-z0-9_.@-]{3,100}$/,
              message: '使用 3–100 位字母、数字或 _ . @ -',
            },
          ]}
        >
          <Input size="large" autoFocus autoComplete="username" />
        </Form.Item>
        <Form.Item
          name="name"
          label="显示名称"
          rules={[
            { required: true, whitespace: true, message: '请输入显示名称' },
            { max: 100, message: '显示名称不能超过 100 字' },
          ]}
        >
          <Input size="large" autoComplete="nickname" />
        </Form.Item>
        <Form.Item
          name="email"
          label="邮箱"
          rules={[
            { required: true, message: '请输入邮箱' },
            { type: 'email', max: 200, message: '请输入有效的邮箱地址' },
          ]}
        >
          <Input size="large" type="email" autoComplete="email" />
        </Form.Item>
        <Form.Item
          name="invitationCode"
          label="邀请码"
          rules={[
            {
              required: true,
              pattern: /^[A-Za-z0-9_-]{43}$/,
              message: '请输入组织管理员签发的邀请码',
            },
          ]}
        >
          <Input.Password size="large" autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="password"
          label="密码"
          rules={[
            { required: true, whitespace: true, message: '请输入密码' },
            { min: 12, message: '密码至少 12 位' },
            {
              validator: (_, value: string | undefined) => {
                if (value && new TextEncoder().encode(value).length > 72) {
                  return Promise.reject(new Error('密码 UTF-8 长度不能超过 72 字节'));
                }
                return Promise.resolve();
              },
            },
          ]}
        >
          <Input.Password size="large" autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          name="confirmation"
          label="确认密码"
          dependencies={['password']}
          rules={[
            { required: true, message: '请再次输入密码' },
            ({ getFieldValue }) => ({
              validator: (_, value: string | undefined) => {
                if (value && value !== getFieldValue('password')) {
                  return Promise.reject(new Error('两次输入的密码不一致'));
                }
                return Promise.resolve();
              },
            }),
          ]}
        >
          <Input.Password size="large" autoComplete="new-password" />
        </Form.Item>
        <Button
          type="primary"
          htmlType="submit"
          size="large"
          block
          loading={registration.isPending}
        >
          注册
        </Button>
        <Button type="link" block onClick={() => onBack()}>
          返回登录
        </Button>
      </Form>
    </>
  );
}
