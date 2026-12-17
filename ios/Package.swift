// swift-tools-version: 6.0
// TermLink for iPhone and iPad - built with xtool (https://github.com/xtool-org/xtool)
// SPDX-License-Identifier: GPL-3.0-or-later
import PackageDescription

let package = Package(
    name: "TermLink",
    platforms: [.iOS(.v17)],
    products: [
        // xtool bundles this library product into the iOS app
        .library(name: "TermLink", targets: ["TermLink"]),
    ],
    targets: [
        .target(name: "TermLink"),
    ],
    swiftLanguageModes: [.v5]
)
