FORMULA_DIR ?= ../formula
GRADLE = /usr/bin/env -u ANDROID_SDK_ROOT ANDROID_HOME="$(CURDIR)/.sdk" ./gradlew --console=plain
WRAPPER_SHA256 = 497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7
ITERATIONS ?= 200000

.PHONY: check check-fast sdk lint test build package-check fuzz network source formula

check: lint test build package-check formula

check-fast: sdk
	$(GRADLE) :app:testReleaseUnitTest

sdk:
	@bash scripts/sdk.sh >/dev/null

lint: sdk
	@python3 -I -c 'import hashlib, sys; sys.exit(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest() != sys.argv[2] and "the Gradle wrapper is not the pinned one")' gradle/wrapper/gradle-wrapper.jar $(WRAPPER_SHA256)
	@for f in scripts/*.sh smoke/*.sh; do bash -n "$$f" || exit 1; done
	@python3 -I -c 'import ast, sys; [ast.parse(open(f).read(), f) for f in sys.argv[1:]]' scripts/*.py smoke/*.py
	$(GRADLE) :app:lintRelease

test: sdk
	$(GRADLE) :app:testReleaseUnitTest

build: sdk
	$(GRADLE) :app:assembleRelease :app:libraries
	bash scripts/check-libraries.sh

package-check: build
	bash scripts/try-package.sh

fuzz: sdk
	$(GRADLE) :app:testReleaseUnitTest -Pfuzz.iterations=$(ITERATIONS) -Pfuzz.seed=$(or $(SEED),$(shell od -An -N4 -tu4 /dev/urandom | tr -d ' '))

network: sdk
	$(GRADLE) :app:testReleaseUnitTest -Pnetwork

source: sdk
	$(GRADLE) :app:librarySources
	bash scripts/source.sh dist

formula:
	@if command -v formula >/dev/null 2>&1; then formula check "$(CURDIR)"; \
	elif [ -f "$(FORMULA_DIR)/cmd/formula/main.go" ]; then mise exec -C "$(FORMULA_DIR)" -- go run ./cmd/formula check "$(CURDIR)"; \
	else echo "formula: not installed and no checkout at $(FORMULA_DIR); clone popcan-app/formula there or set FORMULA_DIR" >&2; exit 1; fi
