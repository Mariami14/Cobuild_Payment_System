const maxXmlBytes = 5 * 1024 * 1024;

async function xlsxRows(file) {
    const buffer = await file.arrayBuffer();
    const zip = new DataView(buffer);
    const decoder = new TextDecoder();
    let directory = -1;
    for (let i = buffer.byteLength - 22; i >= Math.max(0, buffer.byteLength - 65557); i--) {
        if (zip.getUint32(i, true) === 0x06054b50) {
            directory = i;
            break;
        }
    }
    if (directory < 0) throw Error('Excel ფაილი დაზიანებულია.');

    const count = zip.getUint16(directory + 10, true);
    let offset = zip.getUint32(directory + 16, true);
    const entries = new Map();
    for (let i = 0; i < count; i++) {
        if (zip.getUint32(offset, true) !== 0x02014b50) throw Error('Excel ფაილი დაზიანებულია.');
        const nameLength = zip.getUint16(offset + 28, true);
        const extraLength = zip.getUint16(offset + 30, true);
        const commentLength = zip.getUint16(offset + 32, true);
        const name = decoder.decode(new Uint8Array(buffer, offset + 46, nameLength));
        entries.set(name, {
            method: zip.getUint16(offset + 10, true),
            compressedSize: zip.getUint32(offset + 20, true),
            size: zip.getUint32(offset + 24, true),
            offset: zip.getUint32(offset + 42, true)
        });
        offset += 46 + nameLength + extraLength + commentLength;
    }

    async function read(name) {
        const entry = entries.get(name);
        if (!entry) return null;
        if (entry.size > maxXmlBytes || entry.compressedSize > maxXmlBytes) {
            throw Error('Excel-ის სამუშაო ფურცელი ზედმეტად დიდია.');
        }
        if (zip.getUint32(entry.offset, true) !== 0x04034b50) throw Error('Excel ფაილი დაზიანებულია.');
        const start = entry.offset + 30 + zip.getUint16(entry.offset + 26, true) + zip.getUint16(entry.offset + 28, true);
        const chunk = new Uint8Array(buffer, start, entry.compressedSize);
        if (entry.method === 0) return decoder.decode(chunk);
        if (entry.method !== 8 || !globalThis.DecompressionStream) {
            throw Error('ამ ბრაუზერში XLSX ვერ გაიხსნა. შეინახე ფაილი CSV ფორმატით.');
        }
        const stream = new Blob([chunk]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
        const reader = stream.getReader();
        const xml = [];
        let bytes = 0;
        for (;;) {
            const { value, done } = await reader.read();
            if (done) break;
            bytes += value.byteLength;
            if (bytes > maxXmlBytes) {
                await reader.cancel();
                throw Error('Excel-ის სამუშაო ფურცელი ზედმეტად დიდია.');
            }
            xml.push(decoder.decode(value, { stream: true }));
        }
        xml.push(decoder.decode());
        return xml.join('');
    }

    const parser = new DOMParser();
    function parse(xml) {
        const result = parser.parseFromString(xml, 'application/xml');
        if (result.getElementsByTagName('parsererror').length) throw Error('Excel ფაილი დაზიანებულია.');
        return result;
    }
    const workbook = await read('xl/workbook.xml');
    const relationships = await read('xl/_rels/workbook.xml.rels');
    if (!workbook || !relationships) throw Error('Excel ფაილში სამუშაო ფურცელი ვერ მოიძებნა.');
    const sheet = parse(workbook).getElementsByTagName('sheet')[0];
    const relationId = sheet?.getAttribute('r:id');
    const relation = [...parse(relationships).getElementsByTagName('Relationship')]
        .find(row => row.getAttribute('Id') === relationId);
    const target = relation?.getAttribute('Target') || 'worksheets/sheet1.xml';
    const sheetPath = target.startsWith('/') ? target.slice(1) : target.startsWith('xl/') ? target : 'xl/' + target;
    const sheetXml = await read(sheetPath);
    if (!sheetXml) throw Error('Excel-ის პირველი ფურცელი ვერ მოიძებნა.');
    const texts = element => [...element.getElementsByTagName('t')].map(row => row.textContent).join('');
    const stringsXml = await read('xl/sharedStrings.xml');
    const strings = stringsXml ? [...parse(stringsXml).getElementsByTagName('si')].map(texts) : [];

    return [...parse(sheetXml).getElementsByTagName('row')].map(row => {
        const cells = [];
        for (const cell of row.getElementsByTagName('c')) {
            const column = cell.getAttribute('r')?.match(/^[A-Z]+/)?.[0] || 'A';
            let index = 0;
            for (const letter of column) index = index * 26 + letter.charCodeAt(0) - 64;
            let value = cell.getElementsByTagName('v')[0]?.textContent || '';
            if (cell.getAttribute('t') === 's') value = strings[Number(value)] || '';
            if (cell.getAttribute('t') === 'inlineStr') value = texts(cell);
            cells[index - 1] = value;
        }
        return cells;
    });
}

function csvRows(text) {
    const first = text.split(/\r?\n/, 1)[0];
    const separator = first.includes(';') ? ';' : first.includes('\t') ? '\t' : ',';
    const rows = [];
    let row = [], value = '', quoted = false;
    for (let i = 0; i < text.length; i++) {
        const ch = text[i];
        if (ch === '"' && quoted && text[i + 1] === '"') {
            value += ch;
            i++;
        } else if (ch === '"') {
            quoted = !quoted;
        } else if (!quoted && ch === separator) {
            row.push(value);
            value = '';
        } else if (!quoted && (ch === '\r' || ch === '\n')) {
            if (ch === '\r' && text[i + 1] === '\n') i++;
            rows.push([...row, value]);
            row = [];
            value = '';
        } else {
            value += ch;
        }
    }
    if (quoted) throw Error('CSV ფაილში ბრჭყალი დაუხურავია.');
    return [...rows, [...row, value]];
}

export async function readDemand(file) {
    if (file.size > 2 * 1024 * 1024) throw Error('ფაილის მაქსიმალური ზომაა 2 MB.');
    const rows = /\.xlsx$/i.test(file.name) ? await xlsxRows(file) :
        /\.csv$/i.test(file.name) ? csvRows(await file.text()) : [];
    return parseDemandRows(rows);
}

export function parseDemandRows(raw) {
    const rows = raw.filter(row => row.some(value => String(value ?? '').trim()));
    const header = (rows.shift() || []).map(value => String(value ?? '').trim().toLowerCase());
    const codeIndex = header.findIndex(value => /^(კოდი|ნაწილის კოდი|არტიკული|oem|part code|code|sku)$/.test(value));
    const nameIndex = header.findIndex(value => /^(დასახელება|ნაწილის დასახელება|სახელი|ნაწილი|name|part name|description)$/.test(value));
    const makeIndex = header.findIndex(value => /^(მარკა|მანქანის მარკა|make|vehicle make)$/.test(value));
    const vinIndex = header.findIndex(value => /^(vin|ვინ|vin კოდი|ვინ კოდი)$/.test(value));
    if (codeIndex < 0 && nameIndex < 0) throw Error('პირველ სტრიქონში მიუთითე სვეტი „კოდი“ ან „დასახელება“.');
    const cell = (row, index) => String(row[index] ?? '').trim();
    const items = rows.map(row => ({
        code: cell(row, codeIndex).toUpperCase(), name: cell(row, nameIndex),
        make: cell(row, makeIndex), vin: cell(row, vinIndex).toUpperCase()
    })).filter(item => item.code || item.name);
    if (!items.length || items.length > 200) throw Error('ატვირთე სია, რომელშიც 1-დან 200-მდე ნაწილია.');
    return items;
}