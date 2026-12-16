require 'json'

package = JSON.parse(File.read(File.join(__dir__, '..', 'package.json')))

# Core's package.json, found from this folder as Node finds it. It holds the lowest iOS Core runs on, which is this
# pod's too: Calling needs no more. A pod that asks for more than the app's target is left out by Expo, without a
# word, and the app then fails at start with a missing native module.
core = Dir.chdir(__dir__) { JSON.parse(File.read(`node --print "require.resolve('@lokal-dev/react-native-core/package.json')"`.strip)) }

Pod::Spec.new do |s|
  s.name = 'LokalReactNativeCalling'
  s.version = package['version']
  s.summary = 'React Native bridge for the Lokal Calling SDK'
  s.description = s.summary
  s.license = package['license']
  s.author = 'Lokal'
  s.homepage = 'https://github.com/lokal-app/lokal-calling-mobile'
  s.source = { :git => 'https://github.com/lokal-app/lokal-calling-mobile.git', :tag => "calling-v#{s.version}" }
  s.platforms = { :ios => core['lokalCoreSdk']['iosMinimum'] }
  s.swift_version = '5.9'
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.dependency 'LokalReactNativeCore'

  # The app links the Kotlin framework once, through the Swift package Core's host plugin adds.
  # This pod only needs to see it to compile, so it isn't linked here too.
  s.pod_target_xcconfig = {
    'DEFINES_MODULE' => 'YES',
    'SWIFT_COMPILATION_MODE' => 'wholemodule',
    'EXCLUDED_ARCHS[sdk=iphonesimulator*]' => 'x86_64',
    'FRAMEWORK_SEARCH_PATHS[sdk=iphonesimulator*]' => '$(inherited) "$(PODS_ROOT)/../../.lokal-kmp/build/XCFrameworks/current/LokalSdkKmp.xcframework/ios-arm64-simulator"',
    'FRAMEWORK_SEARCH_PATHS[sdk=iphoneos*]' => '$(inherited) "$(PODS_ROOT)/../../.lokal-kmp/build/XCFrameworks/current/LokalSdkKmp.xcframework/ios-arm64"',
  }

  s.source_files = '*.swift'
end
