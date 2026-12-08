.PHONY: build test test-all test-unit test-integration test-arch verify run e2e docker-build docker-up docker-down logs logs-sim clean verify-gate security

build:        ## Compile, including contract generation
	mvn -B clean compile

test:         ## Alias for test-all (the whole suite, no simulator)
	mvn -B test

test-all:     ## Whole suite: unit + web layer + integration + architecture (no simulator)
	mvn -B test

test-unit:    ## Fast feedback: unit tests only (no Spring context, no MockMvc, no simulator)
	mvn -B test -Dtest="*Test,!*IntegrationTest,!*ControllerTest,!*E2ETest"

test-integration: ## Web layer (@WebMvcTest) and full-context integration tests
	mvn -B test -Dtest="*ControllerTest,*IntegrationTest"

test-arch:    ## Architecture rules only (PCI isolation, read-path isolation)
	mvn -B test -Dtest="ArchitectureTest"

verify:       ## Full build: compile, tests, jar (no simulator, no HTML generation)
	mvn -B verify

verify-gate:  ## Release gate: full build + JaCoCo coverage + OWASP scan
	mvn -B clean verify -Pcoverage-gate -Ddependency-check.skip=true

security:  ## OWASP dependency scan (first run syncs the NVD feed; set NVD_API_KEY to speed it up)
	mvn -B org.owasp:dependency-check-maven:check

run:          ## Run the gateway locally (start the simulator with make docker-up first)
	BANK_URL=http://localhost:8080 mvn -B spring-boot:run

e2e:          ## Start the simulator and run the E2E suite (the only target that touches it)
	docker compose up -d bank_simulator
	mvn -B verify -Pe2e
	docker compose down

docker-build: ## Build the container images
	docker compose build

docker-up:    ## Start gateway and simulator
	docker compose up -d

docker-down:  ## Stop everything
	docker compose down

clean:        ## Remove build output
	mvn -B clean

logs:         ## Follow gateway logs in real-time
	docker compose logs -f gateway

logs-sim:     ## Follow bank simulator logs in real-time
	docker compose logs -f bank_simulator
