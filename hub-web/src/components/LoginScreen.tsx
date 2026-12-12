import { Form, Input, Button, Alert, App as AntApp } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ArrowRight, Database, FlaskConical, ShieldCheck, Workflow } from 'lucide-react';
import { useState } from 'react';
import { RegistrationForm } from './RegistrationForm';
import { api } from '../services/api';
import { clearPendingOperations, API_BASE } from '../services/http';
import { replaceSession } from '../services/session';
import { errorMessage } from '../context';

const steps = [
  { icon: Database, title: '数据资产', detail: '不可变版本与完整血缘' },
  { icon: Workflow, title: '加工编排', detail: '清洗、去重、脱敏与合成' },
  { icon: FlaskConical, title: '自动评测', detail: '多维度指标与可复现执行' },
  { icon: ShieldCheck, title: '质量反馈', detail: '门禁卡点与难例回流' },
];

/**
 * 登录页：未认证时整页展示，替代原先的登录弹窗。
 *
 * 设计原因：控制台的门禁是「先登录、再选择项目」，弹窗盖在灰色工作台上会让
 * 未登录用户看到大量不可用导航与空面板。这里改为独立页面，把产品定位、
 * 登录表单与连接状态放在一起，失败原因就地展示，不保存任何密码或令牌。
 */
export function LoginScreen({
  connectionError,
  onRetry,
}: {
  connectionError?: unknown;
  onRetry?: () => unknown;
}) {
  const client = useQueryClient();
  const { message } = AntApp.useApp();
  const [registering, setRegistering] = useState(false);
  const [registeredUsername, setRegisteredUsername] = useState<string>();
  const { data: registrationEnabled } = useQuery({
    queryKey: ['registration-enabled'],
    queryFn: ({ signal }) => api.registrationEnabled(signal),
    enabled: connectionError === undefined,
  });
  const login = useMutation({
    mutationFn: api.login,
    gcTime: 0,
    onSuccess: async (session) => {
      clearPendingOperations();
      await replaceSession(client, session);
      void client.invalidateQueries({ queryKey: ['projects'] });
      void client.invalidateQueries({ queryKey: ['session'] });
      void message.success(`欢迎回来，${session.name}`);
    },
  });

  return (
    <main className="login-page" aria-label="登录">
      <section className="login-brand" aria-label="产品介绍">
        <div className="login-brand-head">
          <img src="/favicon.svg" alt="" />
          <div>
            <strong>数据·评测中心</strong>
            <small>Data &amp; Evaluation Hub</small>
          </div>
        </div>
        <div className="login-brand-copy">
          <p className="login-kicker">多项目通用的数据与评测底座</p>
          <h1>
            让每一次迭代
            <br />
            都有据可循
          </h1>
          <p className="login-lede">沉淀可信的数据版本，编排可复现的评测，把结论回到下一轮改进。</p>
        </div>
        <ol className="login-steps">
          {steps.map((step, index) => (
            <li key={step.title}>
              <span className="login-step-index">{String(index + 1).padStart(2, '0')}</span>
              <step.icon size={17} strokeWidth={1.7} aria-hidden="true" />
              <div>
                <strong>{step.title}</strong>
                <small>{step.detail}</small>
              </div>
            </li>
          ))}
        </ol>
        <p className="login-brand-foot">v0.1.0 · 组织内部系统 · 数据与评测闭环</p>
      </section>

      <section className="login-panel" aria-label="登录表单">
        <div className="login-card">
          <h2>{registering ? '注册账号' : '登录'}</h2>
          <p className="login-subtitle">
            {registering
              ? '使用组织管理员签发的邀请码确认邮箱。已有账号请填写原账号和密码。'
              : '使用组织账号访问已授权的项目空间。'}
          </p>
          {connectionError !== undefined && (
            <Alert
              type="warning"
              showIcon
              className="login-alert"
              message="控制面服务暂不可用"
              description={errorMessage(connectionError)}
              action={
                onRetry && (
                  <Button size="small" onClick={() => void onRetry()}>
                    重试连接
                  </Button>
                )
              }
            />
          )}
          {!registering && login.isError && (
            <Alert
              type="error"
              showIcon
              className="login-alert"
              message="登录失败"
              description={errorMessage(login.error)}
            />
          )}
          {registering ? (
            <RegistrationForm
              onBack={(username) => {
                setRegisteredUsername(username);
                setRegistering(false);
              }}
            />
          ) : (
            <>
              <Form<Parameters<typeof api.login>[0]>
                layout="vertical"
                requiredMark={false}
                preserve={false}
                initialValues={{ username: registeredUsername }}
                onFinish={(values) => login.mutate(values)}
                disabled={login.isPending}
              >
                <Form.Item
                  name="username"
                  label="账号"
                  rules={[{ required: true, whitespace: true, message: '请输入账号' }]}
                >
                  <Input
                    size="large"
                    autoFocus
                    autoComplete="username"
                    placeholder="组织账号"
                    aria-label="账号"
                  />
                </Form.Item>
                <Form.Item
                  name="password"
                  label="密码"
                  rules={[{ required: true, message: '请输入密码' }]}
                >
                  <Input.Password
                    size="large"
                    autoComplete="current-password"
                    placeholder="登录密码"
                    aria-label="密码"
                  />
                </Form.Item>
                <Button
                  type="primary"
                  htmlType="submit"
                  size="large"
                  block
                  loading={login.isPending}
                >
                  登录
                  {!login.isPending && <ArrowRight size={16} aria-hidden="true" />}
                </Button>
              </Form>
              {registrationEnabled && (
                <Button
                  type="link"
                  block
                  disabled={login.isPending}
                  onClick={() => {
                    login.reset();
                    setRegistering(true);
                  }}
                >
                  注册账号
                </Button>
              )}
            </>
          )}
          <p className="login-security">
            会话使用同源 HttpOnly Cookie；密码不会被保存，也不会写入浏览器存储。
          </p>
          <p className="login-endpoint">
            控制面接口 <code>{API_BASE}</code>
          </p>
        </div>
        <p className="login-footer">遇到账号或权限问题，请联系项目管理员。</p>
      </section>
    </main>
  );
}
