// SPDX-License-Identifier: GPL-3.0-only
#include "confirm.h"

#include <QApplication>
#include <QByteArray>
#include <QCoreApplication>
#include <QIcon>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonValue>
#include <QMessageBox>
#include <QPushButton>
#include <QRegularExpression>
#include <QSet>
#include <QTextStream>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <unistd.h>

namespace InstallConfirm {

namespace {

bool validPackage(const QString &package)
{
	static const QRegularExpression re(QStringLiteral("\\A[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+\\z"));
	return package.size() <= 247 && re.match(package).hasMatch();
}

bool validSha256(const QString &s)
{
	static const QRegularExpression re(QStringLiteral("\\A[0-9a-f]{64}\\z"));
	return re.match(s).hasMatch();
}

// Drops control and format characters (including bidirectional overrides) and cuts the text.
QString clean(const QString &in, int max)
{
	QString out;
	for (const QChar c : in) {
		const auto cat = c.category();
		if (cat == QChar::Other_Control || cat == QChar::Other_Format || cat == QChar::Separator_Line
		    || cat == QChar::Separator_Paragraph || cat == QChar::Other_Surrogate)
			continue;
		out += c;
		if (out.size() >= max)
			break;
	}
	return out.trimmed();
}

struct Fail {
	QString message;
};

QString str(const QJsonObject &o, const char *key, int max, bool allowEmpty = false)
{
	const auto v = o.value(QLatin1String(key));
	if (!v.isString())
		throw Fail{QStringLiteral("\"%1\" must be a string").arg(QLatin1String(key))};
	const QString raw = v.toString();
	if (raw.size() > max * 4)
		throw Fail{QStringLiteral("\"%1\" is too long").arg(QLatin1String(key))};
	const QString text = clean(raw, max);
	if (text.isEmpty() && !allowEmpty)
		throw Fail{QStringLiteral("\"%1\" is empty").arg(QLatin1String(key))};
	return text;
}

qint64 integer(const QJsonObject &o, const char *key)
{
	const auto v = o.value(QLatin1String(key));
	const double d = v.toDouble(-1);
	if (!v.isDouble() || d < 0 || d > 9007199254740991.0 || d != double(qint64(d)))
		throw Fail{QStringLiteral("\"%1\" must be a whole number").arg(QLatin1String(key))};
	return qint64(d);
}

QJsonObject object(const QJsonObject &o, const char *key, const QSet<QString> &keys)
{
	const auto v = o.value(QLatin1String(key));
	if (!v.isObject())
		throw Fail{QStringLiteral("\"%1\" must be an object").arg(QLatin1String(key))};
	const auto obj = v.toObject();
	for (auto it = obj.begin(); it != obj.end(); ++it)
		if (!keys.contains(it.key()))
			throw Fail{QStringLiteral("Unknown key \"%1\" in \"%2\"").arg(it.key(), QLatin1String(key))};
	return obj;
}

QString humanSize(qint64 bytes)
{
	if (bytes >= (1 << 20))
		return QObject::tr("%1 MB").arg(double(bytes) / (1 << 20), 0, 'f', 1);
	if (bytes >= 1024)
		return QObject::tr("%1 KB").arg(double(bytes) / 1024, 0, 'f', 0);
	return QObject::tr("%1 bytes").arg(bytes);
}

QString fingerprint(const QString &hex)
{
	QStringList groups;
	for (int i = 0; i + 4 <= hex.size() && i < 32; i += 4)
		groups << hex.mid(i, 4);
	return groups.join(QLatin1Char(' '));
}

} // namespace

bool parse(const QByteArray &json, Review *review, QString *error)
{
	try {
		if (json.size() > MaxInputBytes)
			throw Fail{QStringLiteral("The review is too large")};
		QJsonParseError parseError;
		const auto doc = QJsonDocument::fromJson(json, &parseError);
		if (parseError.error != QJsonParseError::NoError || !doc.isObject())
			throw Fail{QStringLiteral("The review is not a JSON object")};
		const auto root = doc.object();
		static const QSet<QString> rootKeys{QStringLiteral("version"), QStringLiteral("kind"), QStringLiteral("profile"),
		                                     QStringLiteral("requester"), QStringLiteral("app")};
		for (auto it = root.begin(); it != root.end(); ++it)
			if (!rootKeys.contains(it.key()))
				throw Fail{QStringLiteral("Unknown key \"%1\"").arg(it.key())};
		if (integer(root, "version") != 1 || root.value(QLatin1String("kind")).toString() != QLatin1String("install"))
			throw Fail{QStringLiteral("Not a version 1 install review")};
		Review r;
		const auto profile = object(root, "profile", {QStringLiteral("id"), QStringLiteral("name")});
		r.profileId = str(profile, "id", 32);
		r.profileName = str(profile, "name", 64);
		const auto requester = object(root, "requester", {QStringLiteral("package"), QStringLiteral("label")});
		r.requesterPackage = str(requester, "package", 247);
		r.requesterLabel = str(requester, "label", 128, true);
		const auto app = object(root, "app",
		                        {QStringLiteral("package"), QStringLiteral("label"), QStringLiteral("versionName"),
		                         QStringLiteral("versionCode"), QStringLiteral("size"), QStringLiteral("sha256"),
		                         QStringLiteral("verdict"), QStringLiteral("installedVersionName"), QStringLiteral("signers")});
		r.package = str(app, "package", 247);
		r.label = str(app, "label", 128, true);
		r.versionName = str(app, "versionName", 64, true);
		r.versionCode = integer(app, "versionCode");
		r.size = integer(app, "size");
		r.sha256 = str(app, "sha256", 64);
		r.verdict = str(app, "verdict", 16);
		r.installedVersionName = str(app, "installedVersionName", 64, true);
		if (!validPackage(r.requesterPackage) || !validPackage(r.package))
			throw Fail{QStringLiteral("Not a package name")};
		if (!validSha256(r.sha256))
			throw Fail{QStringLiteral("\"sha256\" must be 64 lower-case hex digits")};
		if (r.verdict != QLatin1String("install") && r.verdict != QLatin1String("update") && r.verdict != QLatin1String("reinstall"))
			throw Fail{QStringLiteral("\"verdict\" is not one this question can show")};
		const auto signers = app.value(QLatin1String("signers"));
		if (!signers.isArray() || signers.toArray().isEmpty() || signers.toArray().size() > 8)
			throw Fail{QStringLiteral("\"signers\" must list 1 to 8 certificates")};
		for (const auto &s : signers.toArray()) {
			if (!s.isString() || !validSha256(s.toString()))
				throw Fail{QStringLiteral("A signer is not a SHA-256")};
			r.signers << s.toString();
		}
		*review = r;
		return true;
	} catch (const Fail &f) {
		if (error)
			*error = f.message;
		return false;
	}
}

QString messageText(const Review &r)
{
	const QString name = r.label.isEmpty() ? r.package : r.label;
	const QString who = r.requesterLabel.isEmpty() ? r.requesterPackage : QStringLiteral("%1 (%2)").arg(r.requesterLabel, r.requesterPackage);
	QString action = r.verdict == QLatin1String("update")
	    ? QObject::tr("update to version %1 (from %2)").arg(r.versionName.isEmpty() ? QString::number(r.versionCode) : r.versionName,
	                                                           r.installedVersionName.isEmpty() ? QObject::tr("the installed one") : r.installedVersionName)
	    : r.verdict == QLatin1String("reinstall") ? QObject::tr("reinstall version %1").arg(r.versionName.isEmpty() ? QString::number(r.versionCode) : r.versionName)
	                                              : QObject::tr("install version %1").arg(r.versionName.isEmpty() ? QString::number(r.versionCode) : r.versionName);
	QStringList lines;
	lines << QObject::tr("%1 wants to %2 of %3 in the profile \"%4\".").arg(who, action, name, r.profileName);
	lines << QString();
	lines << QObject::tr("Package: %1").arg(r.package);
	lines << QObject::tr("Size: %1").arg(humanSize(r.size));
	lines << QObject::tr("Signed by: %1").arg(fingerprint(r.signers.constFirst()) + (r.signers.size() > 1 ? QObject::tr(" (and %1 more)").arg(r.signers.size() - 1) : QString()));
	lines << QObject::tr("Checksum: %1").arg(fingerprint(r.sha256));
	lines << QString();
	lines << QObject::tr("Only this exact file will be installed.");
	return lines.join(QLatin1Char('\n'));
}

Answer ask(const Review &review, QWidget *parent)
{
	QMessageBox box(parent);
	box.setObjectName(QStringLiteral("androidInstallConfirmDialog"));
	box.setIcon(QMessageBox::Question);
	box.setWindowTitle(QObject::tr("Install Android app?"));
	box.setTextFormat(Qt::PlainText);
	box.setText(messageText(review));
	auto *install = box.addButton(QObject::tr("Install"), QMessageBox::AcceptRole);
	install->setObjectName(QStringLiteral("androidInstallConfirmAllow"));
	auto *cancel = box.addButton(QMessageBox::Cancel);
	cancel->setObjectName(QStringLiteral("androidInstallConfirmCancel"));
	box.setDefaultButton(cancel);
	box.setEscapeButton(cancel);
	box.exec();
	return box.clickedButton() == install ? Answer::Allow : Answer::Cancelled;
}

int runStandalone(int argc, char *argv[])
{
	if (argc != 2) {
		std::fputs("Expected only --confirm-install; the review comes on standard input.\n", stderr);
		return 2;
	}
	// Without a display Qt would abort; say so and let the service refuse the install.
	const bool display = qEnvironmentVariableIsSet("WAYLAND_DISPLAY") || qEnvironmentVariableIsSet("DISPLAY")
	    || qEnvironmentVariableIsSet("QT_QPA_PLATFORM");
	if (!display) {
		std::fputs("There is no display to ask on.\n", stderr);
		return ExitNoDisplay;
	}
	// Read before the event loop exists, bounded, from the pipe the service opened.
	QByteArray input;
	char buf[4096];
	while (input.size() <= MaxInputBytes) {
		const ssize_t n = ::read(0, buf, sizeof buf);
		if (n < 0 && errno == EINTR)
			continue;
		if (n <= 0)
			break;
		input.append(buf, qsizetype(n));
	}
	Review review;
	QString error;
	if (!parse(input, &review, &error)) {
		std::fprintf(stderr, "%s\n", qPrintable(error));
		return ExitInvalid;
	}
	QApplication app(argc, argv);
	app.setApplicationName(QStringLiteral("rainbow-android-apps"));
	app.setDesktopFileName(QStringLiteral("com.oniimediaworks.rainbow.AndroidApps"));
	app.setWindowIcon(QIcon::fromTheme(QStringLiteral("application-vnd.android.package-archive")));
	const bool allowed = ask(review) == Answer::Allow;
	std::fputs(allowed ? "allow\n" : "cancelled\n", stdout);
	std::fflush(stdout);
	return allowed ? ExitAllow : ExitCancelled;
}

} // namespace InstallConfirm
