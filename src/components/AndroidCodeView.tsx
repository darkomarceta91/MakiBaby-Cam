import React, { useEffect, useState } from 'react';
import { Download, Copy, Check, FileCode2, FolderOpen, Terminal } from 'lucide-react';

interface AndroidFileItem {
  path: string;
  content: string;
}

interface AndroidCodeViewProps {
  adminToken: string;
}

export const AndroidCodeView: React.FC<AndroidCodeViewProps> = ({ adminToken }) => {
  const [files, setFiles] = useState<AndroidFileItem[]>([]);
  const [selectedPath, setSelectedPath] = useState<string>('');
  const [loading, setLoading] = useState(true);
  const [copied, setCopied] = useState(false);
  const [downloading, setDownloading] = useState(false);

  useEffect(() => {
    fetch('/api/android-files', {
      headers: { Authorization: `Bearer ${adminToken}` },
    })
      .then((res) => res.json())
      .then((data) => {
        const list: AndroidFileItem[] = data.files || [];
        setFiles(list);
        const guide = list.find((f) => f.path.includes('DEPLOY_PRODUCTION'));
        setSelectedPath(guide ? guide.path : list[0]?.path || '');
      })
      .catch(() => {})
      .finally(() => setLoading(false));
  }, [adminToken]);

  const activeFile = files.find((f) => f.path === selectedPath);

  function copyActive() {
    if (!activeFile) return;
    navigator.clipboard?.writeText(activeFile.content).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    });
  }

  async function downloadZip() {
    setDownloading(true);
    try {
      const res = await fetch('/api/android-project.zip', {
        headers: { Authorization: `Bearer ${adminToken}` },
      });
      if (!res.ok) return;
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'MakiBabySleep-Android.zip';
      a.click();
      URL.revokeObjectURL(url);
    } finally {
      setDownloading(false);
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4 rounded-3xl bg-[#0F172A] p-6 text-[#FAF8F4]">
        <div className="min-w-0 flex-1">
          <h2 className="font-display text-2xl font-bold text-[#F5EFE6]">
            Android Studio projekat (Telefon + Android TV + Cast)
          </h2>
          <p className="mt-1.5 max-w-2xl text-xs sm:text-sm text-[#CBD5E1]">
            Kompletan Kotlin / Jetpack Compose projekat sa mobile i TV flavor-ima, Google Cast pošiljaocem, Render signalnim serverom i automatskim TURN brokerom.
          </p>
        </div>
        <button
          type="button"
          onClick={downloadZip}
          disabled={downloading}
          className="inline-flex items-center gap-2.5 rounded-2xl bg-[#A8C7FA] px-5 py-3.5 text-sm font-bold text-[#0F172A] hover:bg-[#c3d9fc] transition-colors whitespace-nowrap shrink-0 min-h-[48px] disabled:opacity-60"
        >
          <Download className="h-5 w-5" />
          {downloading ? 'Pakovanje...' : 'Preuzmi Android ZIP'}
        </button>
      </div>

      <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
        <div className="min-w-0 rounded-2xl bg-white p-5 ring-1 ring-[#0F172A]/8">
          <div className="flex items-center gap-2 text-sm font-bold text-[#0F172A]">
            <FolderOpen className="h-4 w-4 text-[#3B6FD8] shrink-0" />
            1. Android Studio ili GitHub Actions
          </div>
          <p className="mt-1.5 text-xs text-[#475569]">
            Otvorite projekat u Android Studio ili pokrenite GitHub Actions workflow za automatsku izradu APK-a.
          </p>
        </div>
        <div className="min-w-0 rounded-2xl bg-white p-5 ring-1 ring-[#0F172A]/8">
          <div className="flex items-center gap-2 text-sm font-bold text-[#0F172A]">
            <Terminal className="h-4 w-4 text-[#3B6FD8] shrink-0" />
            2. Telefon i TV APK varijante
          </div>
          <p className="mt-1.5 text-xs text-[#475569]">
            <span className="font-mono">./gradlew assembleMobileRelease assembleTvRelease</span> gradi posebne APK fajlove za telefon i Android TV.
          </p>
        </div>
        <div className="min-w-0 rounded-2xl bg-white p-5 ring-1 ring-[#0F172A]/8">
          <div className="flex items-center gap-2 text-sm font-bold text-[#0F172A]">
            <FileCode2 className="h-4 w-4 text-[#3B6FD8] shrink-0" />
            3. Zero-config za krajnjeg korisnika
          </div>
          <p className="mt-1.5 text-xs text-[#475569]">
            Podesite <span className="font-mono">DEFAULT_BACKEND_URL</span> pri build-u i sve TURN/Cast vrednosti stižu sa servera.
          </p>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        <aside className="min-w-0 lg:col-span-4 rounded-3xl bg-white p-4 shadow-sm ring-1 ring-[#0F172A]/8 max-h-[600px] overflow-y-auto">
          <p className="px-2 pb-3 text-xs font-semibold text-[#64748B]">
            Fajlovi projekta ({files.length})
          </p>
          {loading ? (
            <p className="px-2 text-xs text-[#64748B]">Učitavanje izvornog koda...</p>
          ) : (
            <div className="space-y-1">
              {files.map((f) => {
                const active = f.path === selectedPath;
                return (
                  <button
                    key={f.path}
                    type="button"
                    onClick={() => setSelectedPath(f.path)}
                    className={`w-full rounded-xl px-3 py-2 text-left font-mono text-xs transition-colors truncate ${
                      active
                        ? 'bg-[#0F172A] text-[#F5EFE6]'
                        : 'text-[#334155] hover:bg-[#FAF8F4]'
                    }`}
                    title={f.path}
                  >
                    {f.path}
                  </button>
                );
              })}
            </div>
          )}
        </aside>

        <section className="min-w-0 lg:col-span-8 rounded-3xl bg-[#0F172A] text-[#E2E8F0] shadow-sm overflow-hidden flex flex-col max-h-[600px]">
          <div className="flex items-center justify-between gap-4 border-b border-white/10 px-5 py-3.5">
            <span className="min-w-0 font-mono text-xs text-[#A8C7FA] truncate">
              {selectedPath || 'Izaberite fajl'}
            </span>
            <button
              type="button"
              onClick={copyActive}
              className="inline-flex items-center gap-1.5 rounded-lg bg-[#1E293B] px-3 py-1.5 text-xs font-medium text-[#F5EFE6] hover:bg-[#334155] shrink-0"
            >
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-400" /> : <Copy className="h-3.5 w-3.5" />}
              {copied ? 'Kopirano' : 'Kopiraj'}
            </button>
          </div>
          <pre className="flex-1 overflow-auto p-5 font-mono text-xs leading-relaxed text-[#E2E8F0]">
            <code>{activeFile?.content || ''}</code>
          </pre>
        </section>
      </div>
    </div>
  );
};
