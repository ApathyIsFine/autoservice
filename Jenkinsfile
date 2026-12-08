// Jenkinsfile — CI/CD-конвейер проекта «Автосервис» (Jenkins Pipeline, Groovy DSL).
// Версия для Windows-агента (bat).
// Включает этапы Build, Static Analysis, Test, Package, Verify Configuration (ЛР №7) и Deliver.
pipeline {

    // Выполнять Pipeline на любом доступном агенте
    agent any

    // ЛР №7: выбор окружения перед запуском сборки (dev или test)
    parameters {
        choice(
            name: 'APP_ENV',
            choices: ['dev', 'test'],
            description: 'Целевое окружение конфигурации приложения (dev или test)'
        )
    }

    options {
        // Если тесты завершились нестабильно (UNSTABLE), следующие этапы не выполняются
        skipStagesAfterUnstable()
    }

    stages {

        // Этап 1. Компиляция основного кода (Checkout SCM Jenkins выполняет автоматически)
        stage('Build') {
            steps {
                bat 'mvn compile'
            }
        }

        // Этап 2. Статический анализ: Checkstyle по правилам из checkstyle.xml
        stage('Static Analysis') {
            steps {
                bat 'mvn checkstyle:check'
            }
        }

        // Этап 3. Автоматическое тестирование: JUnit-тесты
        stage('Test') {
            steps {
                bat 'mvn test'
            }
            post {
                always {
                    // Публикация JUnit-отчётов в интерфейсе Jenkins (вкладка Test Result);
                    // выполняется всегда, даже если тесты упали
                    junit 'target/surefire-reports/*.xml'
                }
            }
        }

        // Этап 4. Упаковка в JAR (тесты уже выполнены на этапе Test)
        stage('Package') {
            steps {
                bat 'mvn package -DskipTests'
            }
        }

        // Этап 5 (ЛР №7). Проверка выбранной внешней конфигурации и запуск приложения
        // с безопасной передачей тестового секрета через Jenkins Credentials
        stage('Verify Configuration') {
            steps {
                script {
                    def allowedEnvs = ['dev', 'test']
                    if (!allowedEnvs.contains(params.APP_ENV)) {
                        error("Неподдерживаемое окружение APP_ENV='${params.APP_ENV}'. Допустимые значения: ${allowedEnvs}")
                    }
                }
                withCredentials([string(credentialsId: 'autoservice-status-key', variable: 'AUTOSERVICE_STATUS_KEY')]) {
                    bat "java -Dapp.config=config/${params.APP_ENV}.properties -jar target/autoservice-1.0-SNAPSHOT.jar --check-config"
                    bat "java -Dapp.config=config/${params.APP_ENV}.properties -jar target/autoservice-1.0-SNAPSHOT.jar"
                }
            }
        }

        // Этап 6 (CD). Доставка: JAR устанавливается в локальный Maven-репозиторий
        // и сохраняется как артефакт сборки Jenkins (раздел Build Artifacts)
        stage('Deliver') {
            steps {
                bat 'mvn -B install -DskipTests'
                archiveArtifacts artifacts: 'target/autoservice-*.jar', fingerprint: true
            }
        }
    }
}
