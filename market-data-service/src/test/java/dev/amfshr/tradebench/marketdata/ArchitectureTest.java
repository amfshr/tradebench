package dev.amfshr.tradebench.marketdata;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import java.util.Set;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.dependencies.Slice;

import dev.amfshr.tradebench.marketdata.belt.BackoffPolicy;
import dev.amfshr.tradebench.marketdata.belt.MarketTelemetry;
import dev.amfshr.tradebench.marketdata.belt.ReconnectClassifier;
import dev.amfshr.tradebench.marketdata.capture.PostgresStore;

/** The package boundaries of the collector and the libraries under it, checked on the compiled main classes. */
@AnalyzeClasses(packages = "dev.amfshr.tradebench", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String SUB_PACKAGES = "dev.amfshr.tradebench.marketdata.(*)..";
    private static final String[] FEATURES = {"..marketdata.app..", "..marketdata.launcher..", "..marketdata.streams..",
            "..marketdata.capture..", "..marketdata.belt..", "..marketdata.heal..", "..marketdata.archive..",
            "..marketdata.jobs..", "..marketdata.metrics.."};

    @ArchTest
    static final ArchRule nothingDependsOnTheEntryPoints = noClasses()
            .that().resideOutsideOfPackage("..marketdata.app..")
            .should().dependOnClassesThat().resideInAPackage("..marketdata.app..")
            .because("app wires the features together; a feature never reaches back into the wiring");

    @ArchTest
    static final ArchRule packagesHaveNoCycles = slices()
            .matching(SUB_PACKAGES)
            .should().beFreeOfCycles();

    @ArchTest
    static final ArchRule beltCaptureHealAndArchiveStayApart = slices()
            .matching(SUB_PACKAGES)
            .that(named("belt", "capture", "heal", "archive"))
            .should().notDependOnEachOther()
            .ignoreDependency(resideInAPackage("..capture.."), belongToAnyOf(MarketTelemetry.class, BackoffPolicy.class))
            .ignoreDependency(resideInAPackage("..heal.."), belongToAnyOf(ReconnectClassifier.class, PostgresStore.class))
            .because("each feature reads top to bottom in its own package");

    @ArchTest
    static final ArchRule onlyTheJobsRunTheHealAndTheArchive = classes()
            .that().resideInAnyPackage("..marketdata.heal..", "..marketdata.archive..")
            .should().onlyHaveDependentClassesThat().resideInAnyPackage(
                    "..marketdata.heal..", "..marketdata.archive..", "..marketdata.jobs..", "..marketdata.app..")
            .because("the heal and the archive run as the daily jobs' phases");

    @ArchTest
    static final ArchRule dbAndEventsSitBelowTheFeatures = noClasses()
            .that().resideInAnyPackage("..marketdata.db..", "..marketdata.events..")
            .should().dependOnClassesThat().resideInAnyPackage(FEATURES)
            .because("every feature uses them, so they can use none");

    @ArchTest
    static final ArchRule onlyTheEntryPointsUseTheMetrics = classes()
            .that().resideInAPackage("..marketdata.metrics..")
            .should().onlyHaveDependentClassesThat().resideInAnyPackage("..marketdata.metrics..", "..marketdata.app..")
            .because("the metrics read the features, so no feature can use them");

    @ArchTest
    static final ArchRule coreDependsOnNothingOfOurs = noClasses()
            .that().resideInAPackage("dev.amfshr.tradebench.core..")
            .should().dependOnClassesThat(ourCodeOutside("dev.amfshr.tradebench.core.."));

    @ArchTest
    static final ArchRule igClientDependsOnNothingOfOurs = noClasses()
            .that().resideInAPackage("dev.amfshr.tradebench.ig..")
            .should().dependOnClassesThat(ourCodeOutside("dev.amfshr.tradebench.ig.."));

    private static DescribedPredicate<Slice> named(String... names) {
        Set<String> wanted = Set.of(names);
        return describe("are " + String.join(", ", names), slice -> wanted.contains(slice.getNamePart(1)));
    }

    private static DescribedPredicate<JavaClass> ourCodeOutside(String home) {
        return resideInAPackage("dev.amfshr.tradebench..").and(resideOutsideOfPackage(home));
    }
}
