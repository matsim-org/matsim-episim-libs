package org.matsim.episim.analysis;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExtractStatusByAgeGroupTest {

	@TempDir
	Path output;

	@Test
	void countsFirstDayOfStatusPerIsoWeekAndAgeGroup() throws IOException {
		// day 1 = Wednesday 2022-09-21; the run ends Sunday 2022-10-09: complete ISO weeks W39 (26.09.) and W40 (03.10.)
		writeInfections(LocalDate.of(2022, 9, 21), 19);
		Files.writeString(output.resolve("calibration1.config.xml"), "");
		Files.writeString(output.resolve("calibration1.persons.tsv"), String.join("\n",
				"personId\thomeIdAttribute\thomeContainerId\thomeContainerCount\tage\tdistrict",
				"a\t\t\t1\t3\tKöln",
				"b\t\t\t1\t14\tKöln",
				"c\t\t\t1\t15\tKöln",
				"d\t\t\t1\t70\tKöln",
				"e\t\t\t1\t\tKöln",
				"f\t\t\t1\t30\tBonn",
				"g\t\t\t1\t40\tKöln",
				"h\t\t\t1\t61\tKöln") + "\n");
		Files.writeString(output.resolve("calibration1.infectionEpisodes.tsv"), String.join("\n",
				"personId\tepisode\tday_showingSymptoms\tday_seriouslySick",
				"a\t1\t6\t",     // Monday 26.09. -> W39
				"b\t1\t12\t",    // Sunday 02.10. -> W39
				"c\t1\t13\t13",  // Monday 03.10. -> W40
				"d\t1\t19\t",    // Sunday 09.10. -> W40
				"e\t1\t6\t",     // no age: left out
				"f\t1\t6\t",     // other district: left out
				"a\t2\t\t",      // never symptomatic
				"g\t1\t2\t",     // before the first complete week
				"h\t1\t-30\t") + "\n"); // restored history before the run

		ExtractStatusByAgeGroup analysis = (ExtractStatusByAgeGroup) new ExtractStatusByAgeGroup()
				.withArgs("--district", "Köln", "--status", "showingSymptoms", "--age-groups", "0,15,60");
		analysis.analyzeOutput(output);

		List<String> lines = Files.readAllLines(output.resolve("calibration1.post.showingSymptomsByAgeGroup.tsv"));
		// group sizes in Köln with age: 0-14 {a, b}, 15-59 {c, g}, 60+ {d, h}
		assertThat(lines).containsExactly(
				"week\t0-14\t15-59\t60+",
				"2022-W39\t100000.0\t0.0\t0.0",
				"2022-W40\t0.0\t50000.0\t50000.0");
	}

	@Test
	void labelsAndGroups() {
		ExtractStatusByAgeGroup analysis = (ExtractStatusByAgeGroup) new ExtractStatusByAgeGroup()
				.withArgs("--district", "x", "--status", "seriouslySick", "--age-groups", "0,5,15,35,60,80");
		assertThat(analysis.fileName()).isEqualTo("post.seriouslySickByAgeGroup.tsv");
		assertThat(List.of(analysis.label(0), analysis.label(2), analysis.label(5))).containsExactly("0-4", "15-34", "80+");
		assertThat(List.of(analysis.groupIndex(4), analysis.groupIndex(5), analysis.groupIndex(34), analysis.groupIndex(99)))
				.containsExactly(0, 1, 2, 5);
	}

	@Test
	void completeIsoWeeksOnly() {
		assertThat(ExtractStatusByAgeGroup.completeWeeks(LocalDate.of(2022, 9, 26), LocalDate.of(2022, 10, 8)))
				.containsExactly(LocalDate.of(2022, 9, 26));
		assertThat(ExtractStatusByAgeGroup.completeWeeks(LocalDate.of(2022, 9, 27), LocalDate.of(2022, 10, 9)))
				.containsExactly(LocalDate.of(2022, 10, 3));
	}

	@Test
	void groupsMustStartAtZero() throws IOException {
		Files.writeString(output.resolve("calibration1.config.xml"), "");
		ExtractStatusByAgeGroup analysis = (ExtractStatusByAgeGroup) new ExtractStatusByAgeGroup()
				.withArgs("--district", "x", "--status", "seriouslySick", "--age-groups", "5,15");
		assertThatThrownBy(() -> analysis.analyzeOutput(output)).isInstanceOf(IllegalArgumentException.class);
	}

	private void writeInfections(LocalDate dayOne, int days) throws IOException {
		List<String> lines = new ArrayList<>(List.of("time\tday\tdate\tdistrict"));
		for (int day = 1; day <= days; day++)
			for (String district : List.of("Köln", "Bonn"))
				lines.add((day * 86400.0) + "\t" + day + "\t" + dayOne.plusDays(day - 1) + "\t" + district);
		Files.write(output.resolve("calibration1.infections.txt"), lines);
	}
}
