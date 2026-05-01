package com.aurorawarmup.prep;

import com.aurorawarmup.aws.AcuConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class BandSidecarTest {

    @Test
    void writeThenReadRoundtrips(@TempDir Path tmp) throws Exception {
        Path sidecar = tmp.resolve(".band");
        BandSidecar.write(sidecar, "cluster-1", new AcuConfig(0.5, 16.0));
        Optional<BandSidecar.Stored> read = BandSidecar.read(sidecar);
        assertThat(read).isPresent();
        assertThat(read.get().clusterId()).isEqualTo("cluster-1");
        assertThat(read.get().band()).isEqualTo(new AcuConfig(0.5, 16.0));
    }

    @Test
    void readMissingFileYieldsEmpty(@TempDir Path tmp) {
        assertThat(BandSidecar.read(tmp.resolve("nope.band"))).isEmpty();
    }

    @Test
    void readMalformedFileYieldsEmpty(@TempDir Path tmp) throws Exception {
        Path sidecar = tmp.resolve(".band");
        Files.writeString(sidecar, "not json at all");
        assertThat(BandSidecar.read(sidecar)).isEmpty();
    }

    @Test
    void deleteRemovesFile(@TempDir Path tmp) throws Exception {
        Path sidecar = tmp.resolve(".band");
        Files.writeString(sidecar, "{}");
        assertThat(Files.exists(sidecar)).isTrue();
        BandSidecar.delete(sidecar);
        assertThat(Files.exists(sidecar)).isFalse();
    }

    @Test
    void deleteMissingFileIsNoOp(@TempDir Path tmp) {
        BandSidecar.delete(tmp.resolve("never-existed.band"));
        // no exception
    }

    @Test
    void writeCreatesParentDirectories(@TempDir Path tmp) throws Exception {
        Path nested = tmp.resolve("not/yet/created/.band");
        BandSidecar.write(nested, "c", new AcuConfig(1.0, 2.0));
        assertThat(Files.exists(nested)).isTrue();
        assertThat(BandSidecar.read(nested)).isPresent();
    }

    @Test
    void writeOverwritesExistingSidecar(@TempDir Path tmp) throws Exception {
        Path sidecar = tmp.resolve(".band");
        BandSidecar.write(sidecar, "old", new AcuConfig(0.5, 4.0));
        BandSidecar.write(sidecar, "new", new AcuConfig(2.0, 32.0));
        BandSidecar.Stored stored = BandSidecar.read(sidecar).orElseThrow();
        assertThat(stored.clusterId()).isEqualTo("new");
        assertThat(stored.band()).isEqualTo(new AcuConfig(2.0, 32.0));
    }

    @Test
    void readPartialJsonYieldsEmpty(@TempDir Path tmp) throws Exception {
        Path sidecar = tmp.resolve(".band");
        Files.writeString(sidecar, "{\"cluster_id\":\"c\",\"min\":0.5}");
        assertThat(BandSidecar.read(sidecar)).isEmpty();
    }

    @Test
    void writtenJsonShapeIsSingleLineFlat(@TempDir Path tmp) throws Exception {
        Path sidecar = tmp.resolve(".band");
        BandSidecar.write(sidecar, "my-cluster", new AcuConfig(0.5, 16.0));
        String contents = Files.readString(sidecar);
        assertThat(contents).doesNotContain("\n");
        assertThat(contents).contains("\"cluster_id\":\"my-cluster\"");
        assertThat(contents).contains("\"min\":0.5");
        assertThat(contents).contains("\"max\":16.0");
    }
}
