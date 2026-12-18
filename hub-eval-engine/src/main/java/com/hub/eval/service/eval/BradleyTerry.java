package com.hub.eval.service.eval;

import com.hub.core.vo.eval.ArenaRatingVO;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeSet;

/** 在单次盲测内拟合 Bradley–Terry。平票各得半胜，双方均差不提供相对偏好。 */
final class BradleyTerry {

    /** 禁止实例化。 */
    private BradleyTerry() {}

    /**
     * 按投票有放回抽样，确定性重放置信区间。
     *
     * @param votes 已按票序固定的封箱票。
     * @param seed 评测标识。
     * @return 按实力降序排列的结果。
     */
    static List<ArenaRatingVO> rank(List<Map<String, Object>> votes, String seed) {
        var targets = new TreeSet<String>();
        for (var row : votes) {
            targets.add((String) row.get("first_target"));
            targets.add((String) row.get("second_target"));
        }
        var ids = List.copyOf(targets);
        int n = ids.size();
        if (n < 2) {
            return List.of();
        }
        int[] counts = new int[n];
        int[][] edges = new int[votes.size()][3];
        for (int i = 0; i < votes.size(); i++) {
            var row = votes.get(i);
            int a = ids.indexOf(row.get("first_target"));
            int b = ids.indexOf(row.get("second_target"));
            counts[a]++;
            counts[b]++;
            edges[i] = new int[] {a, b, switch ((String) row.get("preference")) {
                case "FIRST" -> 2;
                case "SECOND" -> 0;
                default -> 1;
            }};
        }
        var score = fit(n, edges, null);
        var random = new SplittableRandom(seed.hashCode());
        double[][] samples = new double[n][1000];
        for (int round = 0; round < 1000; round++) {
            var draw = fit(n, edges, random);
            for (int i = 0; i < n; i++) {
                samples[i][round] = draw[i];
            }
        }
        var result = new ArrayList<ArenaRatingVO>();
        for (int i = 0; i < n; i++) {
            Arrays.sort(samples[i]);
            result.add(new ArenaRatingVO(ids.get(i), score[i], counts[i] < 2 ? null : samples[i][24],
                    counts[i] < 2 ? null : samples[i][974], counts[i]));
        }
        result.sort(Comparator.comparingDouble(ArenaRatingVO::getRating).reversed());
        return result;
    }

    /**
     * 成对半胜先验防止全胜或重采样断图导致无限估计，迭代后归一化。
     *
     * @param n 候选数。
     * @param edges 候选索引与双倍得分。
     * @param random 空值表示原始观测。
     * @return 相对实力。
     */
    private static double[] fit(int n, int[][] edges, SplittableRandom random) {
        double[][] games = new double[n][n];
        double[] wins = new double[n];
        double[] scores = new double[n];
        Arrays.fill(wins, (n - 1) * 0.5);
        Arrays.fill(scores, 1.0 / n);
        for (int i = 0; i < edges.length; i++) {
            var edge = edges[random == null ? i : random.nextInt(edges.length)];
            games[edge[0]][edge[1]]++;
            games[edge[1]][edge[0]]++;
            wins[edge[0]] += edge[2] / 2.0;
            wins[edge[1]] += 1 - edge[2] / 2.0;
        }
        for (int round = 0; round < 100; round++) {
            double[] next = new double[n];
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double denom = 0;
                for (int j = 0; j < n; j++) {
                    if (i != j) {
                        denom += (games[i][j] + 1) / (scores[i] + scores[j]);
                    }
                }
                next[i] = wins[i] / denom;
                sum += next[i];
            }
            for (int i = 0; i < n; i++) {
                scores[i] = next[i] / sum;
            }
        }
        return scores;
    }
}
