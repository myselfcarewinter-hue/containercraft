package com.containercraft.evaluation;

import java.util.List;
import java.util.Locale;

/**
 * Time-averaged figures for one simulated node, from regular samples. All values are
 * <b>simulated estimates</b>, not hardware measurements.
 *
 * @param samples            number of samples taken
 * @param meanLoad           mean load (the fuller of CPU and memory), 1.0 = full
 * @param meanCpu            mean CPU utilization
 * @param meanMemory         mean memory utilization
 * @param peakLoad           highest load seen
 * @param overloadedFraction share of samples in which the node was over capacity
 */
public record NodeMetrics(String node, long samples, double meanLoad, double meanCpu, double meanMemory,
                          double peakLoad, double overloadedFraction) {

    public static String table(List<NodeMetrics> nodes, double meanImbalance) {
        StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "%-8s %9s %8s %8s %9s %11s%n",
                "NODE", "MEAN-LOAD", "MEAN-CPU", "MEAN-MEM", "PEAK-LOAD", "OVERLOADED"));
        for (NodeMetrics n : nodes) {
            b.append(String.format(Locale.ROOT, "%-8s %8.1f%% %7.1f%% %7.1f%% %8.1f%% %10.1f%%%n",
                    n.node(), n.meanLoad() * 100, n.meanCpu() * 100, n.meanMemory() * 100,
                    n.peakLoad() * 100, n.overloadedFraction() * 100));
        }
        b.append(String.format(Locale.ROOT,
                "mean load imbalance (std dev of node loads, averaged over samples): %.3f%n", meanImbalance));
        b.append("Node figures are simulated estimates from resource requests and chaos settings, not measurements.\n");
        return b.toString();
    }
}
