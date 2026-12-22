// Jenkinsfile — CI/CD-конвейер проекта «Автосервис» (Jenkins Pipeline, Groovy DSL).
// Версия для Windows-агента (bat).
// ЛР №1-8: Checkout -> Build -> Static Analysis -> Test -> Package -> Deploy (Backup) -> Run and Verify (Rollback) -> Deliver.
pipeline {

    // Выполнять Pipeline на любом доступном агенте
    agent any

    // ЛР №7-8: выбор окружения конфигурации перед запуском развертывания (dev или test)
    parameters {
        choice(
            name: 'ENVIRONMENT',
            choices: ['dev', 'test'],
            description: 'Выберите окружение для развертывания и запуска (dev или test)'
        )
    }

    // ЛР №8: отдельный каталог развертывания вне исходного каталога проекта и workspace Jenkins
    environment {
        DEPLOY_DIR = 'C:\\JenkinsDeploy\\Autoservice'
        APP_JAR_SOURCE = 'target\\autoservice-1.0-SNAPSHOT.jar'
        APP_JAR_DEPLOYED = 'C:\\JenkinsDeploy\\Autoservice\\autoservice.jar'
        APP_JAR_BACKUP = 'C:\\JenkinsDeploy\\Autoservice\\backup\\previous-autoservice.jar'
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

        // Этап 3. Автоматическое тестирование: базовые JUnit-тесты (без experimental и ReliabilityTest)
        stage('Test') {
            steps {
                bat 'if exist target\\surefire-reports rmdir /s /q target\\surefire-reports'
                bat 'mvn test -Dtest=!ReliabilityTest,!ExperimentalDiscountTest'
            }
            post {
                always {
                    // Публикация JUnit-отчётов в интерфейсе Jenkins (вкладка Test Result);
                    // выполняется всегда, даже если тесты упали
                    junit 'target/surefire-reports/*.xml'
                }
            }
        }

        // Этап 4 (ЛР №9). Автоматизированное тестирование надёжности:
        // негативные тесты, граничные значения, сохранение состояния и моделирование сбоев
        stage('Reliability Testing') {
            steps {
                echo 'Running reliability tests...'
                bat 'if exist target\\surefire-reports rmdir /s /q target\\surefire-reports'
                bat 'mvn test -Dtest=ReliabilityTest'
            }
            post {
                always {
                    junit 'target/surefire-reports/*.xml'
                }
            }
        }

        // Этап 4. Упаковка в исполняемый JAR (тесты уже выполнены на этапе Test)
        stage('Package') {
            steps {
                bat 'mvn package -DskipTests'
            }
        }

        // Этап 5 (ЛР №8). Проверка артефакта, резервное копирование предыдущей версии
        // и копирование JAR + внешних конфигураций в каталог развертывания
        stage('Deploy') {
            steps {
                script {
                    def allowedEnvs = ['dev', 'test']
                    if (!allowedEnvs.contains(params.ENVIRONMENT)) {
                        error("Неподдерживаемое окружение ENVIRONMENT='${params.ENVIRONMENT}'. Допустимые: ${allowedEnvs}")
                    }
                }
                bat '''
                    @echo off
                    echo [Deploy] Checking built JAR artifact...
                    if not exist "%APP_JAR_SOURCE%" (
                        echo [Deploy] ERROR: Built artifact not found: %APP_JAR_SOURCE%
                        exit /b 1
                    )

                    echo [Deploy] Checking external configuration files...
                    if not exist "config\\dev.properties" (
                        echo [Deploy] ERROR: Missing config\\dev.properties
                        exit /b 1
                    )
                    if not exist "config\\test.properties" (
                        echo [Deploy] ERROR: Missing config\\test.properties
                        exit /b 1
                    )

                    echo [Deploy] Preparing deployment directory: %DEPLOY_DIR%
                    if not exist "%DEPLOY_DIR%" mkdir "%DEPLOY_DIR%" || exit /b 1
                    if not exist "%DEPLOY_DIR%\\config" mkdir "%DEPLOY_DIR%\\config" || exit /b 1
                    if not exist "%DEPLOY_DIR%\\backup" mkdir "%DEPLOY_DIR%\\backup" || exit /b 1

                    if exist "%APP_JAR_DEPLOYED%" (
                        echo [Backup] Saving previous version to %APP_JAR_BACKUP%
                        copy /Y "%APP_JAR_DEPLOYED%" "%APP_JAR_BACKUP%" || (
                            echo [Backup] ERROR: Failed to save previous version; aborting deploy
                            exit /b 1
                        )
                    ) else (
                        echo [Backup] No previous JAR found in %DEPLOY_DIR%; initial deployment
                    )

                    echo [Deploy] Copying new JAR and configurations to %DEPLOY_DIR%
                    copy /Y "%APP_JAR_SOURCE%" "%APP_JAR_DEPLOYED%" || exit /b 1
                    copy /Y "config\\dev.properties" "%DEPLOY_DIR%\\config\\dev.properties" || exit /b 1
                    copy /Y "config\\test.properties" "%DEPLOY_DIR%\\config\\test.properties" || exit /b 1

                    if not exist "%APP_JAR_DEPLOYED%" exit /b 1
                    if not exist "%DEPLOY_DIR%\\config\\dev.properties" exit /b 1
                    if not exist "%DEPLOY_DIR%\\config\\test.properties" exit /b 1
                    echo [Deploy] Deployment files verified successfully.
                '''
            }
        }

        // Этап 6 (ЛР №8). Запуск развернутого JAR с выбранным окружением, Smoke Testing
        // и автоматический откат (Rollback) на предыдущую версию при ошибке
        stage('Run and Verify') {
            steps {
                withCredentials([string(credentialsId: 'autoservice-status-key', variable: 'AUTOSERVICE_STATUS_KEY')]) {
                    script {
                        try {
                            bat """
                                @echo off
                                set "CONFIG_FILE=%DEPLOY_DIR%\\config\\${params.ENVIRONMENT}.properties"
                                echo [Verify] Target environment: ${params.ENVIRONMENT}
                                echo [Verify] Config file: %CONFIG_FILE%
                                if not exist "%CONFIG_FILE%" (
                                    echo [Verify] ERROR: Config file not found: %CONFIG_FILE%
                                    exit /b 1
                                )
                                java -Dapp.config="%CONFIG_FILE%" -jar "%APP_JAR_DEPLOYED%" --check-config
                                if errorlevel 1 exit /b 1
                                java -Dapp.config="%CONFIG_FILE%" -jar "%APP_JAR_DEPLOYED%" --smoke-test
                                if errorlevel 1 exit /b 1
                            """
                        } catch (Exception e) {
                            echo "[Rollback] Verification failed for ${params.ENVIRONMENT}: ${e.message}"
                            bat '''
                                @echo off
                                if exist "%APP_JAR_BACKUP%" (
                                    echo [Rollback] Restoring previous JAR from %APP_JAR_BACKUP%
                                    copy /Y "%APP_JAR_BACKUP%" "%APP_JAR_DEPLOYED%"
                                    if errorlevel 1 (
                                        echo [Rollback] ERROR: Failed to restore previous JAR
                                    ) else (
                                        echo [Rollback] Previous JAR restored successfully
                                    )
                                ) else (
                                    echo [Rollback] No backup JAR found; rollback is not possible on initial deploy
                                )
                            '''
                            throw e
                        }
                    }
                }
            }
        }

        // Этап 7 (CD). Доставка: JAR устанавливается в локальный Maven-репозиторий
        // и сохраняется как артефакт сборки Jenkins (раздел Build Artifacts)
        stage('Deliver') {
            steps {
                bat 'mvn -B install -DskipTests'
                archiveArtifacts artifacts: 'target/autoservice-*.jar', fingerprint: true
            }
        }
    }
}
