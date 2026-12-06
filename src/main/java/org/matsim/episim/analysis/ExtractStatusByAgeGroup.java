package org.matsim.episim.analysis;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.episim.EpisimPerson;
import org.matsim.run.AnalysisCommand;
import picocli.CommandLine;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.*;

/**
 * Weekly number of persons who reach a disease status, per 100,000 persons of each age group, written to
 * {@code post.<status>ByAgeGroup.tsv}. The age groups are chosen to match observed data, e.g. the age groups of the RKI
 * notifications (0-14, 15-59, 60+) for {@code showingSymptoms} or of the ICOSARI hospitalisations
 * (0-4, 5-14, 15-34, 35-59, 60-79, 80+) for {@code seriouslySick}, so that the viewer can show both in one plot.
 * <p>
 * Reads {@code persons.tsv} (age, district) and {@code infectionEpisodes.tsv} (the first day of each status within an
 * infection episode) of the run, see {@link org.matsim.episim.InfectionEpisodeWriter}; a person counts once per episode.
 * Only persons of {@code --district} are counted, numerator and denominator alike. The first column {@code week} is the
 * ISO week ({@code 2022-W40}, Monday to Sunday), the convention of the observed data. There is one row for every ISO week
 * whose seven days all lie within the days of {@code infections.txt}, also for weeks without cases, so that runs which
 * only differ by seed can be averaged row by row.
 */
@CommandLine.Command(
		name = "extractStatusByAgeGroup",
		description = "Weekly persons reaching a disease status per 100k by age group, from infectionEpisodes.tsv and persons.tsv."
)
public class ExtractStatusByAgeGroup implements OutputAnalysis {

	private static final Logger log = LogManager.getLogger(ExtractStatusByAgeGroup.class);

	@CommandLine.Option(names = "--output", defaultValue = "./output/")
	private Path output;

	@CommandLine.Option(names = "--district", description = "District to count, attribute district of the persons", required = true)
	private String district;

	@CommandLine.Option(names = "--status", description = "Disease status whose first day in an episode is counted", required = true)
	private EpisimPerson.DiseaseStatus status;

	@CommandLine.Option(names = "--age-groups", description = "Lower bounds of the age groups, ascending, starting at 0",
			split = ",", required = true)
	private List<Integer> ageGroups;

	public static void main(String[] args) {
		System.exit(new CommandLine(new ExtractStatusByAgeGroup()).execute(args));
	}

	@Override
	public Integer call() throws Exception {
		if (!Files.exists(output)) {
			log.error("Output path {} does not exist.", output);
			return 2;
		}

		AnalysisCommand.forEachScenario(output, path -> {
			try {
				analyzeOutput(path);
			} catch (IOException e) {
				log.warn("Could not process scenario: {}", path, e);
			}
		});

		return 0;
	}

	/** Name of the output file, without the run id. */
	public String fileName() {
		return "post." + status.name() + "ByAgeGroup.tsv";
	}

	@Override
	public void analyzeOutput(Path path) throws IOException {
		validateGroups();

		String id = AnalysisCommand.getScenarioPrefix(path);
		Path personsFile = path.resolve(id + "persons.tsv");
		Path episodesFile = path.resolve(id + "infectionEpisodes.tsv");
		if (!Files.exists(personsFile) || !Files.exists(episodesFile)) {
			log.warn("No persons.tsv or infectionEpisodes.tsv in {}; {} not written", path, fileName());
			return;
		}

		// age group of every person of the district
		Map<String, Integer> groupOf = new HashMap<>();
		int[] sizes = new int[ageGroups.size()];
		try (CSVParser parser = parse(personsFile)) {
			for (CSVRecord record : parser) {
				if (!district.equals(record.get("district")) || record.get("age").isEmpty())
					continue;
				int group = groupIndex(Integer.parseInt(record.get("age")));
				groupOf.put(record.get("personId"), group);
				sizes[group]++;
			}
		}

		// first day of the run (day 1), first and last date of infections.txt
		LocalDate[] range = dateRange(path.resolve(id + "infections.txt"));
		if (range == null) {
			log.warn("No days in infections.txt of {}; {} not written", path, fileName());
			return;
		}
		LocalDate start = range[0];

		// persons reaching the status, by Monday of the ISO week and age group
		Map<LocalDate, int[]> counts = new HashMap<>();
		String column = "day_" + status.name();
		try (CSVParser parser = parse(episodesFile)) {
			if (!parser.getHeaderMap().containsKey(column))
				throw new IllegalStateException("No column " + column + " in " + episodesFile);

			for (CSVRecord record : parser) {
				String day = record.get(column);
				Integer group = groupOf.get(record.get("personId"));
				if (day.isEmpty() || group == null)
					continue;

				// day 1 is the first day of the run (InfectionEpisodeWriter)
				LocalDate date = start.plusDays(Integer.parseInt(day) - 1L);
				counts.computeIfAbsent(date.with(DayOfWeek.MONDAY), k -> new int[ageGroups.size()])[group]++;
			}
		}

		try (BufferedWriter out = Files.newBufferedWriter(path.resolve(id + fileName()))) {
			out.write("week");
			for (int i = 0; i < ageGroups.size(); i++) {
				out.write("\t");
				out.write(label(i));
			}

			for (LocalDate monday : completeWeeks(range[1], range[2])) {
				int[] week = counts.getOrDefault(monday, new int[ageGroups.size()]);
				out.write("\n");
				out.write(String.format("%d-W%02d", monday.get(IsoFields.WEEK_BASED_YEAR), monday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)));
				for (int i = 0; i < ageGroups.size(); i++) {
					out.write("\t");
					out.write(sizes[i] == 0 ? "NaN" : String.valueOf(week[i] * 100_000d / sizes[i]));
				}
			}
			out.write("\n");
		}

		log.info("Wrote {} for {}: group sizes {}", fileName(), path, Arrays.toString(sizes));
	}

	private void validateGroups() {
		if (ageGroups.isEmpty() || ageGroups.get(0) != 0)
			throw new IllegalArgumentException("--age-groups must start at 0: " + ageGroups);
		for (int i = 1; i < ageGroups.size(); i++)
			if (ageGroups.get(i) <= ageGroups.get(i - 1))
				throw new IllegalArgumentException("--age-groups must be ascending: " + ageGroups);
	}

	/** Label of a group, e.g. {@code 0-14} or {@code 60+}: the column names of the observed data of the viewer. */
	String label(int group) {
		if (group == ageGroups.size() - 1)
			return ageGroups.get(group) + "+";
		return ageGroups.get(group) + "-" + (ageGroups.get(group + 1) - 1);
	}

	int groupIndex(int age) {
		int group = 0;
		while (group + 1 < ageGroups.size() && age >= ageGroups.get(group + 1))
			group++;
		return group;
	}

	/** Mondays of the ISO weeks whose seven days lie within first and last. */
	static List<LocalDate> completeWeeks(LocalDate first, LocalDate last) {
		List<LocalDate> weeks = new ArrayList<>();
		LocalDate monday = first.getDayOfWeek() == DayOfWeek.MONDAY ? first : first.with(DayOfWeek.MONDAY).plusWeeks(1);
		for (; !monday.plusDays(6).isAfter(last); monday = monday.plusWeeks(1))
			weeks.add(monday);
		return weeks;
	}

	/** Date of day 1, first and last date of infections.txt; null if it has no rows. */
	private static LocalDate[] dateRange(Path infectionsFile) throws IOException {
		LocalDate dayOne = null;
		LocalDate first = null;
		LocalDate last = null;
		try (CSVParser parser = parse(infectionsFile)) {
			for (CSVRecord record : parser) {
				LocalDate date = LocalDate.parse(record.get("date"));
				if (dayOne == null) dayOne = date.minusDays(Long.parseLong(record.get("day")) - 1);
				if (first == null || date.isBefore(first)) first = date;
				if (last == null || date.isAfter(last)) last = date;
			}
		}
		return first == null ? null : new LocalDate[]{dayOne, first, last};
	}

	private static CSVParser parse(Path file) throws IOException {
		return new CSVParser(Files.newBufferedReader(file),
				CSVFormat.DEFAULT.withDelimiter('\t').withFirstRecordAsHeader());
	}
}
