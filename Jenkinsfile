pipeline {
    agent { label 'windows-docker-java21' }
    options { disableConcurrentBuilds() }
    stages {
        stage('Checkout') { steps { checkout scm } }
        stage('PostgreSQL and Maven verification') {
            steps {
                powershell '.\\demo\\bootstrap.ps1'
                powershell '''
                    . .\\phase2-env.ps1
                    & .\\mvnw.cmd -B -ntp clean verify
                    exit $LASTEXITCODE
                '''
                junit '**/target/*-reports/TEST-*.xml'
            }
        }
        stage('Dashboard') {
            steps {
                dir('frontend') {
                    bat 'npm ci'
                    bat 'npm run build'
                }
            }
        }
        stage('Release evidence') {
            steps {
                powershell 'docker compose config --quiet'
                archiveArtifacts artifacts: '**/target/*.jar,frontend/dist/**/*', fingerprint: true
            }
        }
        stage('Manual release decision') {
            input { message 'Review the build, test results, and release artifacts.' }
            steps { echo 'Release reviewed. Production deployment is outside this pipeline.' }
        }
    }
}
