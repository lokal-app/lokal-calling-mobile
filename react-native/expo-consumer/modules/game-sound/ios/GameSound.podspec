Pod::Spec.new do |s|
  s.name = 'GameSound'
  s.version = '0.1.0'
  s.summary = 'Test only: plays a game sound in a loop, to test how a call meets it'
  s.description = s.summary
  s.license = 'Apache-2.0'
  s.author = 'Lokal'
  s.homepage = 'https://getlokalapp.com'
  s.source = { :git => '' }
  s.platforms = { :ios => '15.1' }
  s.swift_version = '5.9'
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.frameworks = 'AVFoundation'

  s.pod_target_xcconfig = {
    'DEFINES_MODULE' => 'YES',
  }

  s.source_files = '*.swift'
end
