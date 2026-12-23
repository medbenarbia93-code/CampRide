"""Integration smoke test. Only disposable loopback containers and synthetic identities."""
import os, pathlib, secrets, subprocess as sp, tempfile, time

ROOT = pathlib.Path(__file__).resolve().parents[2]
booking = os.environ.get("BOOKING_DIR", ROOT / "Backend/booking-service")
jar = os.environ.get("PAYMENT_JAR", ROOT / "Backend/payment-service/target/payment-service-0.0.1-SNAPSHOT.jar")
java = pathlib.Path(os.environ["JAVA_HOME"]) / "bin/java"
password = secrets.token_urlsafe(32)
env = dict(os.environ, MYSQL_ROOT_PASSWORD=password, MYSQL_ROOT_HOST="%",
           RABBITMQ_DEFAULT_USER="finance", RABBITMQ_DEFAULT_PASS=password,
           SPRING_DATASOURCE_USERNAME="root", SPRING_DATASOURCE_PASSWORD=password,
           SPRING_RABBITMQ_USERNAME="finance", SPRING_RABBITMQ_PASSWORD=password,
           SPRING_RABBITMQ_HOST="127.0.0.1", SPRING_CLOUD_CONFIG_ENABLED="false",
           EUREKA_CLIENT_ENABLED="false", SERVER_PORT="0",
           SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI="http://127.0.0.1:1/unused")
containers = []

def docker(*args):
    return sp.check_output(["docker", *args], env=env, text=True).strip()

def start(image, port, variables, *args):
    flags = [item for key in variables for item in ("-e", key)]
    cid = docker("run", "--rm", "-d", "--memory=512m", "-p", f"127.0.0.1::{port}",
                 *flags, image, *args)
    containers.append(cid)
    return docker("port",cid,str(port)).rsplit(":",1)[1]

def wait_for(check):
    for _ in range(90):
        if check():
            return
        time.sleep(1)
    raise RuntimeError("Timed out preparing isolated finance services")

def mysql_ready():
    return sp.call(["docker","exec",containers[0],"sh","-c",
                    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -h 127.0.0.1 -uroot -e "SELECT 1"'],
                   stdout=sp.DEVNULL,stderr=sp.DEVNULL)==0

def run(log):
    sql = start("mysql:8.4",3306,["MYSQL_ROOT_PASSWORD","MYSQL_ROOT_HOST"],"--innodb-buffer-pool-size=64M")
    env["SPRING_RABBITMQ_PORT"] = start("rabbitmq:3.13-management",5672,
                                        ["RABBITMQ_DEFAULT_USER","RABBITMQ_DEFAULT_PASS"])
    wait_for(mysql_ready)
    url = f"jdbc:mysql://127.0.0.1:{sql}/{{}}_db?createDatabaseIfNotExist=true&serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false"
    env["PAYMENT_TEST_URL"] = url.format("payment")
    env["SPRING_DATASOURCE_URL"] = url.format("payment")
    with sp.Popen([java,"-Xmx256m","-jar",jar],env=env,stdout=log,stderr=sp.STDOUT) as payment:
        try:
            def ready():
                if payment.poll() is not None:
                    raise RuntimeError("Payment failed to start")
                with open(log.name,"rb") as stream:
                    return b"Started PaymentServiceApplication" in stream.read()
            wait_for(ready)
            env["SPRING_DATASOURCE_URL"] = url.format("booking")
            sp.run([os.environ.get("MVN","mvn"),"-q","-Dtest=FinanceJourneyIT","test"],
                   cwd=booking,env=env,stdout=log,stderr=sp.STDOUT,check=True,timeout=180)
        finally:
            payment.terminate()
            try:
                payment.wait(timeout=15)
            except sp.TimeoutExpired:
                payment.kill()

if __name__=="__main__":
    try:
        with tempfile.NamedTemporaryFile(prefix="finance-",delete=False) as log:
            print("Private diagnostic log",log.name,flush=True)
            run(log)
        os.unlink(log.name)
        print("Finance journey passed")
    finally:
        for cid in containers:
            sp.run(["docker","stop","-t","5",cid],stdout=sp.DEVNULL)
