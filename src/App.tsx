const steps = [
  "Нажмите «Скачать APK» на Android-телефоне (Android 8.0 или новее).",
  "Откройте файл и разрешите установку из этого источника.",
  "В приложении выберите видео. Для субтитров из речи один раз скачайте модель языка.",
];

export default function App() {
  return (
    <main className="flex min-h-screen items-center justify-center bg-[#0B0B12] p-6 text-zinc-100">
      <div className="w-full max-w-md space-y-6">
        <header>
          <h1 className="text-4xl font-black text-[#B8FF3D]">ХАЙЛАЙТ</h1>
          <p className="mt-2 text-zinc-300">
            Android-приложение: лучшие моменты стримов → вертикальные клипы с субтитрами.
          </p>
        </header>
        <a
          href="./highlight.apk"
          download="highlight.apk"
          className="block rounded-2xl bg-[#B8FF3D] px-6 py-4 text-center text-lg font-bold text-black focus-visible:outline-4 focus-visible:outline-white"
        >
          Скачать APK · 35,5 МБ
        </a>
        <ol className="list-decimal space-y-2 pl-5 text-zinc-300">
          {steps.map((s) => (
            <li key={s}>{s}</li>
          ))}
        </ol>
        <p className="text-sm text-zinc-400">
          Отладочная сборка 1.0.0. Экспорт ролика ещё не подтверждён на устройстве — проверьте его первым на коротком клипе.
        </p>
        <p className="break-all text-xs text-zinc-500">
          SHA-256: e88452740d015369b6532d818aa291b988e923139defe8f55c25a30031c1ba5d
        </p>
      </div>
    </main>
  );
}
