// SPDX-License-Identifier: GPL-3.0-only
// The native confirmation for an install an Android app asked for (doc/RuntimeService.md, `atl.install`).
// The runtime service starts `rainbow-android-apps --confirm-install`, writes the reviewed
// metadata as one JSON object to its standard input, and reads the answer from the exit status.
#pragma once

#include <QByteArray>
#include <QString>
#include <QStringList>

class QWidget;

namespace InstallConfirm {

// What the service reviewed, nothing the Android app wrote (see parse()).
struct Review {
	QString profileId;
	QString profileName;
	QString requesterPackage;
	QString requesterLabel;
	QString package;
	QString label;
	QString versionName;
	qint64 versionCode = 0;
	qint64 size = 0;
	QString sha256;
	QString verdict; // install, update or reinstall
	QString installedVersionName; // empty unless this replaces an installed copy
	QStringList signers; // lower-case hex SHA-256 of each signing certificate
};

enum class Answer { Allow, Cancelled };

// Exit statuses of `rainbow-android-apps --confirm-install`; the answer is also printed.
constexpr int ExitAllow = 0; // prints "allow"
constexpr int ExitCancelled = 10; // prints "cancelled"
constexpr int ExitInvalid = 11; // the input was not a version 1 review
constexpr int ExitNoDisplay = 12; // nothing to show the question on
constexpr qsizetype MaxInputBytes = 64 * 1024;

// Strict reader: version 1, kind "install", exactly the keys of Review, bounded strings.
// Returns false with `error` set when anything is missing, of the wrong type or unknown.
bool parse(const QByteArray &json, Review *review, QString *error);

// The text the dialog shows, as plain text (never rich text).
QString messageText(const Review &review);

// Shows the modal question. Install is the only way to allow; Cancel, Escape and closing the
// window all answer Cancelled, and Cancel is the default button.
Answer ask(const Review &review, QWidget *parent = nullptr);

// `--confirm-install`: reads stdin, asks, prints the answer. argv must be exactly this one option.
int runStandalone(int argc, char *argv[]);

} // namespace InstallConfirm
