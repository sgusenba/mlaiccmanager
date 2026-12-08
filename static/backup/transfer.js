// Transfer the meet to another PC: export a .mlaicmeet.json file, or preview and import one.
// Everything is shown inline in the section; nothing pops up.
import { withButtonFeedback } from '../js/buttonFeedback.js';
import { formatNumber, locale, t } from '../js/i18n.js';

const API = '/api/meet-transfer';

const exportButton = document.getElementById('transfer-export-btn');
const exportResult = document.getElementById('transfer-export-result');
const fileInput = document.getElementById('transfer-file');
const preview = document.getElementById('transfer-preview');

async function errorOf(response) {
    try {
        const json = await response.json();
        if (json?.error) return json.error;
    } catch { /* not JSON */ }
    return t('common.httpError', { status: response.status });
}

function fileNameOf(response) {
    const match = /filename="?([^";]+)"?/.exec(response.headers.get('Content-Disposition') || '');
    return match ? match[1] : 'wettkampf.mlaicmeet.json';
}

/** An element with classes and text; text is never parsed as HTML, since names come from the file. */
function el(tag, className = '', text = null) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== null && text !== undefined) node.textContent = text;
    return node;
}

function formatDate(value) {
    if (!value) return '';
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? value : date.toLocaleDateString(locale);
}

function formatTime(value) {
    if (!value) return t('transfer.unknown');
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? value : date.toLocaleString(locale);
}

// --- export ---

function showExportResult(text, isError) {
    exportResult.textContent = text;
    exportResult.className = `text-sm mt-2 ${isError ? 'text-red-700' : 'text-gray-600'}`;
}

async function exportMeet() {
    try {
        await withButtonFeedback(exportButton, async () => {
            const response = await fetch(`${API}/export`, { cache: 'no-store' });
            if (!response.ok) throw new Error(await errorOf(response));
            const name = fileNameOf(response);
            const url = URL.createObjectURL(await response.blob());
            const link = document.createElement('a');
            link.href = url;
            link.download = name;
            document.body.appendChild(link);
            link.click();
            link.remove();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            showExportResult(t('transfer.exported', { file: name }), false);
        });
    } catch (error) {
        showExportResult(t('transfer.error.export', { error: error.message }), true);
    }
}

// --- preview and import ---

function counts(info) {
    return t('transfer.counts', {
        competitors: formatNumber(info.competitors ?? 0),
        starts: formatNumber(info.starts ?? 0),
        results: formatNumber(info.results ?? 0),
        teams: formatNumber(info.teams ?? 0)
    });
}

function disciplineNames(list) {
    return list.map(d => d.short_name ? `${d.name} (${d.short_name})` : d.name).join(', ');
}

function list(items, className) {
    const ul = el('ul', `list-disc pl-5 space-y-1 ${className}`);
    items.forEach(item => ul.appendChild(el('li', '', item)));
    return ul;
}

function row(dl, label, value) {
    dl.appendChild(el('dt', 'text-gray-500', label));
    dl.appendChild(el('dd', 'text-gray-900', value));
}

function renderPreview(file, view) {
    preview.replaceChildren();
    preview.classList.remove('hidden');

    const pkg = view.package;
    const here = view.this_pc;
    preview.appendChild(el('h4', 'font-semibold mb-2', t('transfer.previewTitle', { file: file.name })));

    const dl = el('dl', 'grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 mb-4');
    const dates = [formatDate(pkg.date_from), formatDate(pkg.date_to)].filter(Boolean).join(' – ');
    row(dl, t('transfer.meet'), [pkg.meet_name || t('transfer.noName'), dates].filter(Boolean).join(', '));
    row(dl, t('transfer.contents'), counts(pkg));
    row(dl, t('transfer.exportedAt'), formatTime(pkg.created_at));
    row(dl, t('transfer.versionFile'), pkg.app_version || t('transfer.unknown'));
    row(dl, t('transfer.versionHere'), here.app_version || t('transfer.unknown'));
    preview.appendChild(dl);

    const catalog = view.catalog;
    const catalogLines = [];
    if (catalog.added.length) catalogLines.push(t('transfer.added', { list: disciplineNames(catalog.added) }));
    if (catalog.reactivated.length) catalogLines.push(t('transfer.reactivated', { list: disciplineNames(catalog.reactivated) }));
    if (catalog.max_disciplines) catalogLines.push(t('transfer.maxRaised', catalog.max_disciplines));
    if (catalog.changed.length) catalogLines.push(t('transfer.changedCount', { count: catalog.changed.length }));
    preview.appendChild(el('h5', 'font-semibold mb-1', t('transfer.disciplines')));
    preview.appendChild(catalogLines.length
        ? list(catalogLines, 'text-gray-700 mb-4')
        : el('p', 'text-gray-700 mb-4', t('transfer.disciplinesSame')));

    if (view.warnings.length) {
        const box = el('div', 'bg-amber-50 border border-amber-200 text-amber-800 rounded-md px-4 py-3 mb-4');
        box.appendChild(el('p', 'font-semibold mb-1', t('transfer.warnings')));
        box.appendChild(list(view.warnings, ''));
        preview.appendChild(box);
    }
    if (view.problems.length) {
        const box = el('div', 'bg-red-50 border border-red-200 text-red-800 rounded-md px-4 py-3 mb-4');
        box.appendChild(el('p', 'font-semibold mb-1', t('transfer.problems')));
        box.appendChild(list(view.problems, ''));
        preview.appendChild(box);
    }

    const actions = el('div', 'flex flex-wrap items-center gap-3');
    let replace = null;
    if (view.can_import && view.needs_replace) {
        const box = el('div', 'bg-red-50 border border-red-200 text-red-800 rounded-md px-4 py-3 mb-4');
        box.appendChild(el('p', 'mb-2', t('transfer.replaceWarning', {
            meet: here.meet_name || t('transfer.noName'),
            competitors: formatNumber(here.competitors)
        })));
        const label = el('label', 'flex items-center gap-2');
        replace = el('input', 'h-4 w-4');
        replace.type = 'checkbox';
        replace.id = 'transfer-replace';
        label.appendChild(replace);
        label.appendChild(el('span', '', t('transfer.replaceConfirm')));
        box.appendChild(label);
        preview.appendChild(box);
    }

    const importButton = el('button',
        'bg-red-600 text-white px-4 py-2 rounded-md hover:bg-red-700 transition-colors disabled:opacity-50',
        t('transfer.import'));
    importButton.type = 'button';
    importButton.id = 'transfer-import-btn';
    const update = () => { importButton.disabled = !view.can_import || (replace !== null && !replace.checked); };
    update();
    replace?.addEventListener('change', update);
    importButton.addEventListener('click', () => importMeet(file, replace?.checked === true, importButton));

    const cancelButton = el('button',
        'bg-white border border-gray-300 text-gray-700 px-4 py-2 rounded-md hover:bg-gray-50 transition-colors',
        t('common.cancel'));
    cancelButton.type = 'button';
    cancelButton.addEventListener('click', reset);

    actions.appendChild(importButton);
    actions.appendChild(cancelButton);
    preview.appendChild(actions);
    preview.appendChild(el('p', 'text-gray-500 mt-3', t('transfer.safety')));
}

function showPreviewError(text) {
    preview.replaceChildren(el('p', 'bg-red-50 border border-red-200 text-red-800 rounded-md px-4 py-3', text));
    preview.classList.remove('hidden');
}

function reset() {
    fileInput.value = '';
    preview.replaceChildren();
    preview.classList.add('hidden');
}

async function previewFile() {
    const file = fileInput.files[0];
    if (!file) {
        reset();
        return;
    }
    preview.replaceChildren(el('p', 'text-gray-500', t('transfer.checking')));
    preview.classList.remove('hidden');
    try {
        const response = await fetch(`${API}/preview`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: file
        });
        if (!response.ok) throw new Error(await errorOf(response));
        renderPreview(file, await response.json());
    } catch (error) {
        showPreviewError(t('transfer.error.preview', { error: error.message }));
    }
}

async function importMeet(file, replaceExisting, button) {
    button.disabled = true;
    try {
        const response = await fetch(`${API}/import?replace_existing=${replaceExisting}`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: file
        });
        if (!response.ok) throw new Error(await errorOf(response));
        const result = await response.json();
        fileInput.value = '';
        const done = el('div', 'bg-green-50 border border-green-200 text-green-800 rounded-md px-4 py-3');
        done.appendChild(el('p', 'font-semibold', t('transfer.imported', {
            meet: result.package.meet_name || t('transfer.noName')
        })));
        if (result.safety_copy) done.appendChild(el('p', '', t('transfer.safetyCopy', { file: result.safety_copy })));
        const link = el('a', 'underline', t('transfer.openMeet'));
        link.href = '/meet/';
        done.appendChild(link);
        preview.replaceChildren(done);
    } catch (error) {
        button.disabled = false;
        preview.appendChild(el('p', 'bg-red-50 border border-red-200 text-red-800 rounded-md px-4 py-3 mt-3',
            t('transfer.error.import', { error: error.message })));
    }
}

exportButton.addEventListener('click', exportMeet);
fileInput.addEventListener('change', previewFile);
