.PHONY: test test-go test-core test-android build-go build-android all

all: test

test:
	./test_all.sh

test-go:
	cd server && go test -race -v ./...

test-core:
	export JAVA_HOME=$${JAVA_HOME:?Set JAVA_HOME to your JDK directory} && \
	export PATH="$$JAVA_HOME/bin:$$PATH" && \
	./gradlew :core:jvmTest :core:linuxX64Test

test-android:
	export JAVA_HOME=$${JAVA_HOME:?Set JAVA_HOME to your JDK directory} && \
	export ANDROID_HOME=$${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK directory} && \
	export PATH="$$JAVA_HOME/bin:$$PATH" && \
	./gradlew testDebugUnitTest

build-go:
	cd server && go build -o directvc .

build-android:
	export JAVA_HOME=$${JAVA_HOME:?Set JAVA_HOME to your JDK directory} && \
	export ANDROID_HOME=$${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK directory} && \
	export PATH="$$JAVA_HOME/bin:$$PATH" && \
	./gradlew assembleDebug
