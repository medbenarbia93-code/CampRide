# Seven-service integration preview

This preview combines committed feature snapshots in a new private temporary directory. It never switches branches or merges commits. Use deploy/demo/stage-features.sh from the deployment branch with Docker Compose v2, Git, Python 3, Bash, JDK 17 and Maven available. Set DEMO_BUILD=host and DEMO_MVN to an absolute Maven path if needed. The script prints its staging path, records the exact commit for each service in revisions.txt, builds nine jars and checks Compose configuration.

Use BOOKING_REF, PAYMENT_REF, CAMPING_REF, EQUIPMENT_REF COMMUNICATION_REF and FRONTEND_REF to pin specific commits. By default the script reads local feature branches. A full clone with the appropriate refs is required.

In the printed directory, run these commands in order.

    ./extended.sh up
    ./extended.sh web
    ./extended.sh journey
    ./extended.sh stop

The temporary directory contains generated credentials. Keep it private while using this preview and retain it to restart the same volumes. Never publish the directory, generated environment files or unredacted Compose output. Stop preserves volumes. Avoid running two demos simultaneously on a 4 GB Docker VM. The project name is unique per staging directory. Host ports are fixed, including Gateway 28080 and Keycloak 28180. Use these addresses when configuring an external browser client. The optional web command builds the staged Angular application with Node 24 and npm, sets its runtime configuration and serves it via Nginx on http://localhost:4200.

The journey uses seeded member, driver and organizer accounts and OAuth code flow with PKCE. It creates synthetic records through the Gateway and checks cancellation, refund, messaging and seat recovery. It does not test self-registration. Each invocation leaves its synthetic records in the preview databases.

## Smaller financial integration test

From an assembled snapshot with the Payment jar built, run python3 deploy/demo/test-finance.py. Set JAVA_HOME to JDK 17 and optionally MVN to a Maven executable. This uses temporary loopback MySQL and RabbitMQ containers. The seat provider and JWT decoder are mocks. RabbitMQ intentionally has no Carpooling queue so a returned confirmation must not prevent compensation.

## CI

Jenkinsfile.integration is a separate job definition. It requires a dedicated trusted agent with Node 24, npm and Docker on the same host, the specified agent label, and all feature refs accessible as origin branches. It is not enabled in the existing Jenkins configuration. Do not publish feature refs without project owner approval. Scope the job to trusted commits and keep temporary build directories private.
