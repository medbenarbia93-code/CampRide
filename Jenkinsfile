pipeline {
    agent any

    options {
        timestamps()
        buildDiscarder(logRotator(numToKeepStr: '10'))
        disableConcurrentBuilds()
    }

    environment {
        SERVICE_DIR = 'Backend/payment-service'
        IMAGE_NAME  = 'campride/payment-service'
        IMAGE_TAG   = "${env.BUILD_NUMBER}"
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
            }
        }

        stage('Build & Test') {
            steps {
                sh """
                    if command -v mvn >/dev/null 2>&1; then
                        mvn -f ${SERVICE_DIR}/pom.xml clean test
                    else
                        docker run --rm \
                            -v "\$PWD/${SERVICE_DIR}":/workspace \
                            -v maven-repo:/root/.m2 \
                            -w /workspace \
                            maven:3.9.9-eclipse-temurin-17-alpine \
                            mvn clean test
                    fi
                """
            }
            post {
                always {
                    junit allowEmptyResults: true, testResults: "${SERVICE_DIR}/target/surefire-reports/*.xml"
                }
            }
        }

        stage('Docker Build') {
            steps {
                sh """
                    docker build \
                        -t ${IMAGE_NAME}:${IMAGE_TAG} \
                        -t ${IMAGE_NAME}:latest \
                        ${SERVICE_DIR}
                """
            }
        }

        stage('Deploy Container') {
            steps {
                sh """
                    docker compose up -d mysql rabbitmq payment-service
                """
            }
        }
    }

    post {
        success {
            echo "Pipeline succeeded: ${IMAGE_NAME}:${IMAGE_TAG} built and deployed."
        }
        failure {
            echo "Pipeline failed at stage. Check console logs and JUnit test reports."
        }
        always {
            sh 'docker image prune -f || true'
        }
    }
}

