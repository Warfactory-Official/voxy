@Library('wf-ci') _

wfBuild(
    repo: 'voxy',
    jdk: '21',
    branches: ['multiversion'],
    build: 'build --no-daemon',
    archive: 'versions/*/build/libs/*.jar',
    latest: [
        tag: 'latest',
        title: 'Latest build (${sha})',
        notes: 'Automated build of ${sha}',
        filesCmd: '''
rm -rf dist && mkdir dist
find versions -type f -path '*/build/libs/*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-dev.jar' ! -name '*-slim.jar' | sort \\
  | while read -r jar; do cp "$jar" "dist/$(basename "$(dirname "$(dirname "$(dirname "$jar")")")")-$(basename "$jar")"; done
ls dist/*.jar
''',
        latest: false,
    ],
)
