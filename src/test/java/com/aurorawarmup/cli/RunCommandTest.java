package com.aurorawarmup.cli;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Validates picocli binding for the v0.2 risk-mitigation flags. These were added
 * as RunCommand fields without a CLI-level test; this fixture asserts that the
 * flags wire to the right field, that the defaults are correct, and that the
 * IAM flags coexist with the other connection options.
 */
class RunCommandTest {

    private RunCommand parse(String... args) {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(args);
        return cmd;
    }

    private static final String[] REQUIRED = {
            "--jdbc-url", "jdbc:aws-wrapper:postgresql://h/db",
            "--jdbc-user", "u",
            "--rds-cluster-id", "c"
    };

    @Test
    void iamFlagsArePopulatedWhenSupplied() {
        RunCommand cmd = parse(concat(REQUIRED,
                "--iam-region", "us-west-2",
                "--iam-host", "my-cluster.cluster-XYZ.us-west-2.rds.amazonaws.com"));
        assertThat(cmd.iamRegion).isEqualTo("us-west-2");
        assertThat(cmd.iamHost).isEqualTo("my-cluster.cluster-XYZ.us-west-2.rds.amazonaws.com");
    }

    @Test
    void iamFlagsDefaultToNull() {
        RunCommand cmd = parse(REQUIRED);
        assertThat(cmd.iamRegion).isNull();
        assertThat(cmd.iamHost).isNull();
    }

    @Test
    void iamHostIsOptionalWhenRegionGiven() {
        RunCommand cmd = parse(concat(REQUIRED, "--iam-region", "us-east-1"));
        assertThat(cmd.iamRegion).isEqualTo("us-east-1");
        assertThat(cmd.iamHost).isNull();
    }

    @Test
    void restoreBandOnStartupDefaultsFalse() {
        RunCommand cmd = parse(REQUIRED);
        assertThat(cmd.restoreBandOnStartup).isFalse();
    }

    @Test
    void restoreBandOnStartupFlagFlipsTrue() {
        RunCommand cmd = parse(concat(REQUIRED, "--restore-band-on-startup"));
        assertThat(cmd.restoreBandOnStartup).isTrue();
    }

    @Test
    void skipJdbcUrlRewriteDefaultsFalse() {
        RunCommand cmd = parse(REQUIRED);
        assertThat(cmd.skipJdbcUrlRewrite).isFalse();
    }

    @Test
    void skipJdbcUrlRewriteFlagFlipsTrue() {
        RunCommand cmd = parse(concat(REQUIRED, "--skip-jdbc-url-rewrite"));
        assertThat(cmd.skipJdbcUrlRewrite).isTrue();
    }

    @Test
    void allFourNewFlagsCoexist() {
        RunCommand cmd = parse(concat(REQUIRED,
                "--iam-region", "us-west-2",
                "--iam-host", "h.example.com",
                "--restore-band-on-startup",
                "--skip-jdbc-url-rewrite"));
        assertThat(cmd.iamRegion).isEqualTo("us-west-2");
        assertThat(cmd.iamHost).isEqualTo("h.example.com");
        assertThat(cmd.restoreBandOnStartup).isTrue();
        assertThat(cmd.skipJdbcUrlRewrite).isTrue();
    }

    private static String[] concat(String[] head, String... tail) {
        String[] out = new String[head.length + tail.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(tail, 0, out, head.length, tail.length);
        return out;
    }
}
