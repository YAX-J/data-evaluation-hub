import { flattenNav, type NavItem } from './nav';

/** 本地页面搜索：标题或别名包含关键词即可命中，前缀命中排前。 */
export function matchNavItems(query: string, limit = 5): NavItem[] {
  const text = query.trim().toLowerCase();
  if (!text) {
    return [];
  }
  const scored = flattenNav()
    .map((item) => {
      const label = item.label.toLowerCase();
      const aliases = (item.aliases ?? []).map((alias) => alias.toLowerCase());
      const prefix = label.startsWith(text) || aliases.some((alias) => alias.startsWith(text));
      const contains = label.includes(text) || aliases.some((alias) => alias.includes(text));
      return contains ? { item, score: prefix ? 2 : 1 } : undefined;
    })
    .filter((entry): entry is { item: NavItem; score: number } => !!entry)
    .sort((a, b) => b.score - a.score);
  return scored.slice(0, limit).map((entry) => entry.item);
}
