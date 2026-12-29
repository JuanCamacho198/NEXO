import { open } from '@tauri-apps/plugin-dialog';
import { IMPORTABLE_BOOK_EXTENSIONS } from '$lib/shared/books/bookFormat';

export type FilePickerResult = {
  path: string;
  name: string;
};

export type FolderPickerResult = {
  path: string;
  name: string;
};

// Native OS file dialogs match single trailing extensions on macOS/GTK, so
// compound `.fb2.zip` is surfaced via `zip` in the picker filter while
// `importSourceFormatFromFileName` strictly validates `.fb2.zip` on import.
const dialogExtensions = Array.from(
  new Set(IMPORTABLE_BOOK_EXTENSIONS.map((ext) => (ext === 'fb2.zip' ? 'zip' : ext))),
);

const filters = [
  {
    name: 'Books',
    extensions: dialogExtensions,
  },
];

export async function pickFile(): Promise<FilePickerResult | null> {
  const selected = await open({
    multiple: false,
    filters,
    title: 'Select a book',
  });

  if (!selected) {
    return null;
  }

  const filePath = selected as string;
  const parts = filePath.split(/[\\/]/);
  const name = parts[parts.length - 1];

  return {
    path: filePath,
    name,
  };
}

export async function pickFiles(): Promise<FilePickerResult[]> {
  const selected = await open({
    multiple: true,
    filters,
    title: 'Select books or audiobook files',
  });
  if (!selected) return [];
  const paths = Array.isArray(selected) ? selected : [selected];
  return paths.map((filePath) => {
    const parts = filePath.split(/[\\/]/);
    return {
      path: filePath,
      name: parts[parts.length - 1],
    };
  });
}

export async function pickImage(): Promise<FilePickerResult | null> {
  const selected = await open({
    multiple: false,
    filters: [
      {
        name: 'Images',
        extensions: ['png', 'jpg', 'jpeg', 'webp', 'gif'],
      },
    ],
    title: 'Select a cover image',
  });

  if (!selected) {
    return null;
  }

  const filePath = selected as string;
  const parts = filePath.split(/[\\/]/);
  const name = parts[parts.length - 1];

  return {
    path: filePath,
    name,
  };
}

export async function pickFolder(title = 'Select a folder'): Promise<FolderPickerResult | null> {
  const selected = await open({
    directory: true,
    multiple: false,
    title,
  });

  if (!selected) {
    return null;
  }

  const folderPath = selected as string;
  const parts = folderPath.split(/[\\/]/).filter((part) => part.length > 0);
  const name = parts.length > 0 ? parts[parts.length - 1] : folderPath;

  return {
    path: folderPath,
    name,
  };
}
