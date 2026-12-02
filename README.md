# Автосервис

Консольное Java-приложение для оформления заказов на ремонт. Для ЛР № 6 (вариант 4) добавлен локальный режим мониторинга на базе Micrometer, Prometheus и Grafana.

## Сборка и запуск

Нужны JDK 17 или новее и Maven. В каждом новом терминале перед сборкой или запуском Java перейдите в корень проекта. Если проект находится в другом каталоге, подставьте свой путь.

```powershell
Set-Location -LiteralPath 'C:\Users\Apathychka\Desktop\ЛАБЫ\ИППРПО\autoservice-lab4\autoservice'
mvn -B compile checkstyle:check test package
java -jar target/autoservice-1.0-SNAPSHOT.jar
```

Обычный запуск выполняет сценарии журналирования и завершает процесс. Журнал приложения хранится в `logs/`. Для мониторинга запустите JAR в отдельном терминале.

```powershell
Set-Location -LiteralPath 'C:\Users\Apathychka\Desktop\ЛАБЫ\ИППРПО\autoservice-lab4\autoservice'
java -jar target/autoservice-1.0-SNAPSHOT.jar --monitoring
```

Метрики доступны на [127.0.0.1:8081/metrics](http://127.0.0.1:8081/metrics). При запуске счётчики равны нулю и хранятся до завершения процесса.

## Prometheus и Grafana на Windows

В примерах указаны пути к проекту и программам на этой машине. При переносе проекта обновите переменные с путями. Блоки можно выполнить из любого каталога, в том числе из `C:\Windows\System32`. [Загрузки Prometheus](https://prometheus.io/download/), [загрузки Grafana](https://grafana.com/grafana/download?platform=windows)

Если страница Targets уже показывает `autoservice` со статусом `UP`, используйте запущенный Prometheus. Для нового запуска выполните в отдельном терминале следующее. [Targets](http://127.0.0.1:9090/targets)

```powershell
$project = 'C:\Users\Apathychka\Desktop\ЛАБЫ\ИППРПО\autoservice-lab4\autoservice'
$prometheusHome = 'C:\Users\Apathychka\Downloads\prometheus-3.16.0.windows-amd64\prometheus-3.16.0.windows-amd64'
$config = Join-Path $project 'monitoring\prometheus.yml'
$data = Join-Path $project 'target\prometheus-data'
& (Join-Path $prometheusHome 'promtool.exe') check config $config
if ($LASTEXITCODE -eq 0) {
    & (Join-Path $prometheusHome 'prometheus.exe') "--config.file=$config" "--storage.tsdb.path=$data" '--web.listen-address=127.0.0.1:9090'
}
```

Конфигурация задаёт опрос приложения каждые 5 секунд.

Если дашборд уже открывается на порту 3000, используйте запущенную Grafana. Для нового запуска выполните блок в третьем терминале. В примере используется проверенная переносимая Grafana 12.3.6 из `target`. Путь `$grafanaHome` должен оканчиваться именем каталога. Если порт 3000 занят другим экземпляром Grafana, установите `GF_SERVER_HTTP_PORT` в `3001` и откройте дашборд на этом порту. [Дашборд на порту 3000](http://127.0.0.1:3000/d/autoservice-lab6), [дашборд на порту 3001](http://127.0.0.1:3001/d/autoservice-lab6)

```powershell
$project = 'C:\Users\Apathychka\Desktop\ЛАБЫ\ИППРПО\autoservice-lab4\autoservice'
$grafanaHome = Join-Path $project 'target\grafana-12.3.6'
$env:GF_PATHS_DATA = Join-Path $project 'target\grafana-data'
New-Item -ItemType Directory -Force -Path $env:GF_PATHS_DATA -ErrorAction Stop | Out-Null
$env:GF_SERVER_HTTP_ADDR = '127.0.0.1'
$env:GF_SERVER_HTTP_PORT = '3000'
$env:GF_PATHS_LOGS = Join-Path $env:GF_PATHS_DATA 'log'
$env:GF_PATHS_PLUGINS = Join-Path $env:GF_PATHS_DATA 'plugins'
$env:GF_PATHS_PROVISIONING = Join-Path $project 'monitoring\grafana\provisioning'
$env:AUTOSERVICE_DASHBOARD_DIR = Join-Path $project 'monitoring\grafana\dashboards'
& (Join-Path $grafanaHome 'bin\grafana.exe') server --homepath $grafanaHome
```

При первом локальном запуске с новой базой данных Grafana использует учётные данные `admin / admin` и предлагает сменить пароль.

## Эксперимент

Сначала проверьте исходные значения в [Prometheus](http://127.0.0.1:9090/query) или на дашборде. Затем из отдельного терминала выполните успешный сценарий, дождитесь обновления и выполните ошибочный сценарий.

```powershell
curl.exe -i -X POST http://127.0.0.1:8081/demo/success
# Дождитесь следующего опроса Prometheus.
curl.exe -i -X POST http://127.0.0.1:8081/demo/error
```

Успешный сценарий возвращает HTTP 200. Он создаёт заказ, дважды меняет статус ремонта и закрывает заказ. Ошибочный сценарий возвращает HTTP 400 и учитывает одну отклонённую попытку создать заказ на чужой автомобиль.

| PromQL | До операций | После успеха | После ошибки |
| --- | ---: | ---: | ---: |
| `autoservice_operations_total` | 0 | 4 | 5 |
| `autoservice_operations_success_total` | 0 | 4 | 4 |
| `autoservice_operations_error_total` | 0 | 0 | 1 |
| `autoservice_orders_total{result="success"}` | 0 | 1 | 1 |
| `autoservice_orders_total{result="error"}` | 0 | 0 | 1 |

Смена статуса, закрытие и отмена заказа учитываются в общих счётчиках. Предметная метрика учитывает только создание заказа. Запросы на чтение заказов и опрос `/metrics` счётчики не меняют. График в Grafana показывает накопленный счётчик операций за выбранный период.

## Jenkins

В задании Jenkins выберите **Pipeline script from SCM**, укажите Git-репозиторий, ветку с изменениями и путь `Jenkinsfile`. Для агента Windows должны быть доступны Java и Maven. Jenkins выполняет Checkout, Build, Static Analysis, Test, Package и Deliver. Последний этап архивирует исполняемый JAR, а этап Test публикует отчёты JUnit.

[Отчёт по лабораторной работе № 6](REPORT-LAB6.md)
