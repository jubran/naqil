#!/bin/sh
# Xcode Cloud: regenerate the Xcode project from project.yml so that new files are included.
set -e
cd "$CI_PRIMARY_REPOSITORY_PATH/ios"
export HOMEBREW_NO_AUTO_UPDATE=1
brew install xcodegen
xcodegen generate
