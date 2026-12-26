package com.example.weatherbridgemcp;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The layering from {@code AGENTS.md}, as a test. It reads the compiled production classes only.
 *
 * <pre>
 * controller -> service -> audit -> exception
 *               service -> model
 * controller -> exception
 * security      uses no other package in this repo
 * root package  wires the beans and may use any package
 * </pre>
 *
 * <p>Each rule below names the packages one package may use. Its {@code because} text says how to
 * fix a failure. If a rule fails, move the code. Do not widen the rule to make it pass.
 */
@AnalyzeClasses(packages = ArchitectureTest.ROOT, importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    static final String ROOT = "com.example.weatherbridgemcp";

    private static final String CONTROLLER = ROOT + ".controller..";
    private static final String SERVICE = ROOT + ".service..";
    private static final String AUDIT = ROOT + ".audit..";
    private static final String SECURITY = ROOT + ".security..";
    private static final String MODEL = ROOT + ".model..";
    private static final String EXCEPTION = ROOT + ".exception..";

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");
    private static final int MAX_LINES = 400;

    @ArchTest
    static final ArchRule packages_have_no_cycles =
            slices().matching(ROOT + ".(*)..").should().beFreeOfCycles()
                    .because("packages in a cycle cannot be changed or tested apart. "
                            + "Move the shared type down into model or exception, or pass the value in as an argument");

    @ArchTest
    static final ArchRule every_class_has_a_place_in_the_layering =
            classes().should().resideInAnyPackage(ROOT, CONTROLLER, SERVICE, AUDIT, SECURITY, MODEL, EXCEPTION)
                    .because("a new package needs a place in the layering. Add it to this test with the packages "
                            + "it may use, and to the Layering section of AGENTS.md");

    @ArchTest
    static final ArchRule controller_uses_only_service_and_exception =
            classes().that().resideInAPackage(CONTROLLER)
                    .should().onlyDependOnClassesThat(areOutsideThisRepoOrIn(CONTROLLER, SERVICE, EXCEPTION))
                    .because("the REST test endpoints must go through WeatherService, so that input checks, "
                            + "the audit line and error mapping are the same as for an MCP call. "
                            + "Add a method to the service. Do not use model, audit or security from a controller");

    @ArchTest
    static final ArchRule service_uses_only_audit_model_and_exception =
            classes().that().resideInAPackage(SERVICE)
                    .should().onlyDependOnClassesThat(areOutsideThisRepoOrIn(SERVICE, AUDIT, MODEL, EXCEPTION))
                    .because("the service holds the tools and the OpenWeatherMap client and must not know who "
                            + "calls it. Keep REST code in controller and servlet filters in security, "
                            + "and pass what the service needs in as arguments");

    @ArchTest
    static final ArchRule audit_uses_only_exception =
            classes().that().resideInAPackage(AUDIT)
                    .should().onlyDependOnClassesThat(areOutsideThisRepoOrIn(AUDIT, EXCEPTION))
                    .because("the service calls the audit log, not the other way round. "
                            + "Pass a new value in through ToolAuditLog.Call. Do not import the caller");

    @ArchTest
    static final ArchRule security_stands_alone =
            classes().that().resideInAPackage(SECURITY)
                    .should().onlyDependOnClassesThat(areOutsideThisRepoOrIn(SECURITY))
                    .because("the filters run before a request reaches a tool and must work without the rest "
                            + "of the application. Pass settings in through the constructor");

    @ArchTest
    static final ArchRule model_uses_no_other_package =
            classes().that().resideInAPackage(MODEL)
                    .should().onlyDependOnClassesThat(areOutsideThisRepoOrIn(MODEL))
                    .because("model holds the shape of the OpenWeatherMap responses and nothing else. "
                            + "Put behaviour in service");

    @ArchTest
    static final ArchRule exception_uses_no_other_package =
            classes().that().resideInAPackage(EXCEPTION)
                    .should().onlyDependOnClassesThat(areOutsideThisRepoOrIn(EXCEPTION))
                    .because("controller, service and audit all use exception, so a dependency back on one of "
                            + "them would make a cycle. Carry what a handler needs in the exception itself");

    /** A line limit is not a dependency rule, so it reads the source files and not the classes. */
    @ArchTest
    static void no_main_source_file_is_over_the_line_limit(JavaClasses classes) {
        assertThat(MAIN_SOURCES)
                .as("the line limit reads %s. Run the tests from the repo root, as make check does", MAIN_SOURCES)
                .isDirectory();
        List<String> tooLong;
        try (Stream<Path> files = Files.walk(MAIN_SOURCES)) {
            tooLong = files.filter(file -> file.toString().endsWith(".java"))
                    .filter(file -> lineCount(file) > MAX_LINES)
                    .map(file -> file + " (" + lineCount(file) + " lines)")
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        assertThat(tooLong)
                .as("no file under %s may be over %d lines. Split the file: move one job, such as the "
                        + "upstream client or the text formatting, into its own class in the same package",
                        MAIN_SOURCES, MAX_LINES)
                .isEmpty();
    }

    private static long lineCount(Path file) {
        try (Stream<String> lines = Files.lines(file)) {
            return lines.count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Classes from the JDK and from libraries are always allowed. In this repo, only the named packages are. */
    private static DescribedPredicate<JavaClass> areOutsideThisRepoOrIn(String... allowedPackages) {
        return resideOutsideOfPackage(ROOT + "..")
                .or(resideInAnyPackage(allowedPackages))
                .as("are outside this repo or in %s", String.join(", ", allowedPackages));
    }
}
