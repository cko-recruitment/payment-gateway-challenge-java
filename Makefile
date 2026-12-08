.PHONY: build test verify run e2e docker-build docker-up docker-down docs clean verify-gate security

build:        ## Compile, including contract generation
	mvn -B clean compile

test:         ## Unit and web-layer tests (no simulator)
	mvn -B test

verify:       ## Full build: tests, jar and both HTML docs (no simulator)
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

docs:         ## Generate design.html and api.html only
	mvn -B prepare-package

clean:        ## Remove build output
	mvn -B clean
