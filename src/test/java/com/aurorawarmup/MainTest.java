package com.aurorawarmup;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.assertj.core.api.Assertions.assertThat;

class MainTest {

    @Test
    void topLevelHelpExitsZeroAndListsSubcommands() {
        StringWriter out = new StringWriter();
        int code = newCmd(out, new StringWriter()).execute("--help");
        assertThat(code).isEqualTo(0);
        String text = out.toString();
        assertThat(text).contains("aurora-pg-warmup");
        assertThat(text).contains("run");
        assertThat(text).contains("sweep");
        assertThat(text).contains("compare");
    }

    @Test
    void runSubcommandHelpExitsZero() {
        StringWriter out = new StringWriter();
        int code = newCmd(out, new StringWriter()).execute("run", "--help");
        assertThat(code).isEqualTo(0);
        assertThat(out.toString()).containsIgnoringCase("run");
    }

    @Test
    void sweepSubcommandHelpExitsZero() {
        StringWriter out = new StringWriter();
        int code = newCmd(out, new StringWriter()).execute("sweep", "--help");
        assertThat(code).isEqualTo(0);
    }

    @Test
    void compareSubcommandHelpExitsZero() {
        StringWriter out = new StringWriter();
        int code = newCmd(out, new StringWriter()).execute("compare", "--help");
        assertThat(code).isEqualTo(0);
    }

    @Test
    void unknownSubcommandExitsNonZero() {
        StringWriter err = new StringWriter();
        int code = newCmd(new StringWriter(), err).execute("nonsense");
        assertThat(code).isNotZero();
    }

    private static CommandLine newCmd(StringWriter out, StringWriter err) {
        return new CommandLine(new Main())
                .setOut(new PrintWriter(out))
                .setErr(new PrintWriter(err));
    }
}
