// SPDX-License-Identifier: GPL-3.0-only
// The native install question for `atl.install` (src/confirm.cpp), shown for real on Qt's offscreen
// platform: the dialog is found and answered the way a person would, and the actual
// `rainbow-android-apps --confirm-install` program is run for its input and display checks.
#include "confirm.h"

#include <QApplication>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMessageBox>
#include <QProcess>
#include <QPushButton>
#include <QTest>
#include <QTimer>
#include <functional>

using namespace InstallConfirm;

static QJsonObject reviewJson()
{
	const QString sha(64, QLatin1Char('a'));
	return QJsonObject{
	    {"version", 1},
	    {"kind", "install"},
	    {"profile", QJsonObject{{"id", "work"}, {"name", "Work"}}},
	    {"requester", QJsonObject{{"package", "org.example.store"}, {"label", "Example Store"}}},
	    {"app", QJsonObject{{"package", "org.example.target"},
	                        {"label", "Target"},
	                        {"versionName", "2.0"},
	                        {"versionCode", 20},
	                        {"size", 4096},
	                        {"sha256", sha},
	                        {"verdict", "update"},
	                        {"installedVersionName", "1.0"},
	                        {"signers", QJsonArray{QString(64, QLatin1Char('b'))}}}},
	};
}

static QByteArray bytes(const QJsonObject &o)
{
	return QJsonDocument(o).toJson(QJsonDocument::Compact);
}

class ConfirmTest : public QObject
{
	Q_OBJECT

	// Polls for the modal dialog, then runs `act` on it once.
	static void whenDialogShown(const std::function<void(QMessageBox *)> &act)
	{
		auto *timer = new QTimer(qApp);
		timer->setInterval(10);
		QObject::connect(timer, &QTimer::timeout, qApp, [timer, act] {
			auto *box = qobject_cast<QMessageBox *>(QApplication::activeModalWidget());
			if (!box)
				return;
			timer->stop();
			timer->deleteLater();
			act(box);
		});
		timer->start();
	}

private Q_SLOTS:
	void parsesTheServiceReview()
	{
		Review r;
		QString error;
		QVERIFY2(parse(bytes(reviewJson()), &r, &error), qPrintable(error));
		QCOMPARE(r.package, QStringLiteral("org.example.target"));
		QCOMPARE(r.profileName, QStringLiteral("Work"));
		QCOMPARE(r.versionCode, qint64(20));
		const auto text = messageText(r);
		QVERIFY(text.contains(QStringLiteral("Example Store (org.example.store) wants to update to version 2.0 (from 1.0) of Target")));
		QVERIFY(text.contains(QStringLiteral("org.example.target")));
		QVERIFY(text.contains(QStringLiteral("aaaa aaaa aaaa")));
		QVERIFY(text.contains(QStringLiteral("Only this exact file")));
	}

	void rejectsAnythingElse_data()
	{
		QTest::addColumn<QByteArray>("input");
		QTest::newRow("empty") << QByteArray();
		QTest::newRow("not-json") << QByteArray("allow");
		QTest::newRow("array") << QByteArray("[]");
		auto withRoot = [](const QString &key, const QJsonValue &v) {
			auto o = reviewJson();
			o[key] = v;
			return bytes(o);
		};
		QTest::newRow("version-2") << withRoot("version", 2);
		QTest::newRow("kind") << withRoot("kind", "uninstall");
		QTest::newRow("unknown-root-key") << withRoot("command", "rm -rf /");
		auto badApp = [](const QString &key, const QJsonValue &v) {
			auto o = reviewJson();
			auto app = o["app"].toObject();
			app[key] = v;
			o["app"] = app;
			return bytes(o);
		};
		QTest::newRow("unknown-app-key") << badApp("path", "/tmp/x");
		QTest::newRow("bad-sha") << badApp("sha256", "ABC");
		QTest::newRow("bad-package") << badApp("package", "../x");
		QTest::newRow("bad-verdict") << badApp("verdict", "downgrade");
		QTest::newRow("no-signers") << badApp("signers", QJsonArray());
		QTest::newRow("negative-code") << badApp("versionCode", -1);
		QTest::newRow("oversize") << QByteArray(MaxInputBytes + 1, ' ');
	}

	void rejectsAnythingElse()
	{
		QFETCH(QByteArray, input);
		Review r;
		QString error;
		QVERIFY(!parse(input, &r, &error));
		QVERIFY(!error.isEmpty());
	}

	void controlCharactersNeverReachTheDialog()
	{
		auto o = reviewJson();
		auto app = o["app"].toObject();
		app["label"] = QStringLiteral("Tar\u202eget\nInstall everything");
		o["app"] = app;
		Review r;
		QVERIFY(parse(bytes(o), &r, nullptr));
		QVERIFY(!r.label.contains(QChar(0x202E)));
		QVERIFY(!r.label.contains(QLatin1Char('\n')));
	}

	void installButtonAllows()
	{
		Review r;
		QVERIFY(parse(bytes(reviewJson()), &r, nullptr));
		bool shown = false;
		whenDialogShown([&](QMessageBox *box) {
			shown = true;
			QCOMPARE(box->textFormat(), Qt::PlainText);
			QCOMPARE(box->defaultButton()->objectName(), QStringLiteral("androidInstallConfirmCancel"));
			box->findChild<QPushButton *>(QStringLiteral("androidInstallConfirmAllow"))->click();
		});
		QCOMPARE(ask(r), Answer::Allow);
		QVERIFY(shown);
	}

	void cancelButtonCancels()
	{
		Review r;
		QVERIFY(parse(bytes(reviewJson()), &r, nullptr));
		whenDialogShown([](QMessageBox *box) { box->findChild<QPushButton *>(QStringLiteral("androidInstallConfirmCancel"))->click(); });
		QCOMPARE(ask(r), Answer::Cancelled);
	}

	void closingTheWindowCancels()
	{
		Review r;
		QVERIFY(parse(bytes(reviewJson()), &r, nullptr));
		whenDialogShown([](QMessageBox *box) { box->close(); });
		QCOMPARE(ask(r), Answer::Cancelled);
	}

	void escapeCancels()
	{
		Review r;
		QVERIFY(parse(bytes(reviewJson()), &r, nullptr));
		whenDialogShown([](QMessageBox *box) { QTest::keyClick(box, Qt::Key_Escape); });
		QCOMPARE(ask(r), Answer::Cancelled);
	}

	void theRealProgramChecksItsInput()
	{
		const QString exe = qEnvironmentVariable("ATL_APPS_EXECUTABLE");
		QVERIFY(QFileInfo(exe).isExecutable());
		auto run = [&](const QStringList &args, const QByteArray &input, bool display) {
			QProcess p;
			auto env = QProcessEnvironment::systemEnvironment();
			env.remove(QStringLiteral("DISPLAY"));
			env.remove(QStringLiteral("WAYLAND_DISPLAY"));
			env.remove(QStringLiteral("QT_QPA_PLATFORM"));
			if (display)
				env.insert(QStringLiteral("QT_QPA_PLATFORM"), QStringLiteral("offscreen"));
			p.setProcessEnvironment(env);
			p.start(exe, args);
			p.write(input);
			p.closeWriteChannel();
			if (!p.waitForFinished(15000)) {
				p.kill();
				p.waitForFinished();
				return -1;
			}
			return p.exitStatus() == QProcess::NormalExit ? p.exitCode() : -2;
		};
		QCOMPARE(run({"--confirm-install"}, "not json", true), ExitInvalid);
		QCOMPARE(run({"--confirm-install"}, bytes(reviewJson()), false), ExitNoDisplay);
		// Anything besides the one option, such as metadata on the command line, is refused.
		QCOMPARE(run({"--confirm-install", bytes(reviewJson())}, bytes(reviewJson()), true), 2);
	}
};

int main(int argc, char *argv[])
{
	qputenv("QT_QPA_PLATFORM", "offscreen");
	QApplication app(argc, argv);
	ConfirmTest test;
	return QTest::qExec(&test, argc, argv);
}

#include "confirm_test.moc"
