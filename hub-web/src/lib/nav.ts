import {
  Blocks,
  Bot,
  Database,
  FileText,
  FlaskConical,
  GitBranch,
  LayoutDashboard,
  Settings,
  ShieldCheck,
  Trophy,
  Users,
  Workflow,
  type LucideIcon,
} from 'lucide-react';

/** 侧栏与命令面板共用的导航项；aliases 供搜索匹配，不显示在界面上。 */
export type NavItem = {
  to: string;
  label: string;
  icon: LucideIcon;
  aliases?: string[];
};

export type NavGroup = { title: string; items: NavItem[] };

export const navGroups: NavGroup[] = [
  {
    title: '工作空间',
    items: [
      { to: '/', label: '项目概览', icon: LayoutDashboard, aliases: ['首页', '概览', 'dashboard'] },
      { to: '/datasets', label: '数据资产', icon: Database, aliases: ['数据集', '数据'] },
      { to: '/pipelines', label: '加工流水线', icon: Workflow, aliases: ['流水线', '编排', 'dag'] },
    ],
  },
  {
    title: '评测中心',
    items: [
      { to: '/suts', label: '被测对象', icon: Bot, aliases: ['模型', '服务版本', 'sut'] },
      { to: '/suites', label: '评测套件', icon: Blocks, aliases: ['套件', '标准', 'suite'] },
      {
        to: '/evaluations',
        label: '评测任务',
        icon: FlaskConical,
        aliases: ['评测', '任务', 'eval'],
      },
      { to: '/reports', label: '报告汇总', icon: FileText, aliases: ['报告', '汇总'] },
      { to: '/leaderboard', label: '效果榜单', icon: Trophy, aliases: ['榜单', '排行'] },
      { to: '/arena', label: '人工盲测', icon: Users, aliases: ['盲测', '投票', '评审'] },
      { to: '/gates', label: '质量门禁', icon: ShieldCheck, aliases: ['门禁', '发布卡点'] },
    ],
  },
  {
    title: '管理',
    items: [
      { to: '/plugins', label: '插件中心', icon: GitBranch, aliases: ['插件', '算子'] },
      { to: '/credentials', label: '凭证托管', icon: ShieldCheck, aliases: ['凭证', '密钥'] },
      {
        to: '/settings',
        label: '空间设置',
        icon: Settings,
        aliases: ['设置', '成员', '配额', '审计'],
      },
    ],
  },
];

/** 扁平化导航项，供搜索与面包屑复用。 */
export function flattenNav(): NavItem[] {
  return navGroups.flatMap((group) => group.items);
}
