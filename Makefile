.PHONY: check

# The one check command. CI runs this same target.
# It does a clean build, runs every test (unit, integration and the ArchUnit
# layering test in ArchitectureTest) and packages the jar.
# Needs Java 21 and Maven on the PATH. No API key is needed.
check:
	mvn clean verify --no-transfer-progress
