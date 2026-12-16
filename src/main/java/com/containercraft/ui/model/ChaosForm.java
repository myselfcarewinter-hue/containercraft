package com.containercraft.ui.model;

import com.containercraft.chaos.FailureScenario;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Chaos Lab form without JavaFX (unit-tested): the six scenario types of spec Module G with a
 * plain-words description and a ready-to-edit example in the text form the {@code chaos} command uses,
 * the targets of the simulated test bed, and the check of a typed scenario.
 *
 * <p>Simulated workloads are named {@code svc-1..svc-N}, their instances {@code svc-1-1, svc-1-2, ...},
 * and nodes {@code node-1..node-M} (as in {@code SimulationSetup}).
 */
public final class ChaosForm {

    private ChaosForm() {
    }

    /** A scenario type: label, what it does, and an example built for a target. */
    public enum ScenarioType {
        CRASH("Process crash", "Ends one running instance once, at the given time.",
                "crash:target=%2$s,at=30s"),
        RANDOM_CRASH("Random crashes", "Every period, each running instance of the target crashes with probability p.",
                "random-crash:p=0.1,every=10s,target=%1$s"),
        STARTUP_DELAY("Slow startup", "Instances of the target take this much longer to start, in a time window.",
                "startup-delay:target=%1$s,extra=20s,from=1m,until=3m"),
        RESOURCE_SPIKE("Resource spike", "The target uses N times its CPU and memory for a while (may hit the node's "
                + "memory limit).", "resource-spike:target=%1$s,cpu=2,mem=3,at=1m,for=2m"),
        NODE_OVERLOAD("Node overload", "Extra background CPU and memory on one node for a while.",
                "node-overload:node=%3$s,cpu=2000,mem=6000,at=1m,for=2m"),
        REPEATED_FAILURE("Repeated failure", "Crashes one instance several times in a row: a crash loop test.",
                "repeated-failure:target=%2$s,times=5,every=10s,at=30s");

        private final String label;
        private final String description;
        private final String template;

        ScenarioType(String label, String description, String template) {
            this.label = label;
            this.description = description;
            this.template = template;
        }

        public String label() {
            return label;
        }

        public String description() {
            return description;
        }

        /**
         * The example for one target.
         *
         * @param workload a workload name, e.g. svc-1
         * @param instance an instance id, e.g. svc-1-1
         * @param node     a node id, e.g. node-1
         */
        public String example(String workload, String instance, String node) {
            return String.format(template, workload, instance, node);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** Workloads first, then their instances: everything a scenario can target. */
    public static List<String> targets(int workloads, int instances) {
        List<String> out = new ArrayList<>();
        for (int w = 1; w <= workloads; w++) {
            out.add("svc-" + w);
        }
        for (int w = 1; w <= workloads; w++) {
            for (int i = 1; i <= instances; i++) {
                out.add("svc-" + w + "-" + i);
            }
        }
        return out;
    }

    /** The workload a target belongs to ({@code svc-2-1} -> {@code svc-2}; a workload stays itself). */
    public static String workloadOf(String target) {
        String[] p = target.split("-");
        return p.length >= 3 ? p[0] + "-" + p[1] : target;
    }

    /** An instance of a target ({@code svc-2} -> {@code svc-2-1}; an instance stays itself). */
    public static String instanceOf(String target) {
        return target.split("-").length >= 3 ? target : target + "-1";
    }

    /** Empty if the text is a valid scenario, otherwise what is wrong (from the scenario parser). */
    public static Optional<String> check(String text) {
        try {
            FailureScenario.parse(text);
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.of(e.getMessage());
        }
    }
}
