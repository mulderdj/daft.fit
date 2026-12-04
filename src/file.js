// @ts-check
import { extensionOf, EXTENSIONS, TEXT_EXTENSIONS, BINARY_EXTENSIONS } from './workouts/formats.js';
//
// File Handler
//
import { dateToDashString } from './utils.js';

class FileHandler {
    Type = {
        OctetStream: 'application/octet-stream',
        textPlain: 'text/plain',
        TextPlain: 'text/plain',
    }

    constructor(args) {
        /** @type {((blob: Blob, name: string, mimeType: string) => Promise<void> | void) | null} */
        this.exporter = null;
    }
    /** @param {((blob: Blob, name: string, mimeType: string) => Promise<void> | void) | null} fn */
    setExporter(fn) {
        this.exporter = fn;
    }
    readTextFile(file) {
        const self = this;
        const reader = new FileReader();
        reader.readAsText(file);

        return new Promise((resolve, reject) => {
            reader.onload = function(event) {
                return resolve(reader.result);
            };
            reader.onerror = function(event) {
                return reject(reader.error);
            };
        });
    }
    readBinaryFile(file) {
        const self = this;
        const reader = new FileReader();
        reader.readAsArrayBuffer(file);

        return new Promise((resolve, reject) => {
            reader.onload = function(event) {
                return resolve(reader.result);
            };
            reader.onerror = function(event) {
                return reject(reader.error);
            };
        });
    }
    unsupportedFormat(name) {
        return Promise.reject(new Error(
            `${name} is not a supported workout file. Use one of: ${EXTENSIONS.map(e => '.' + e).join(', ')}.`
        ));
    }
    read(file) {
        const self = this;
        const ext = extensionOf(file.name);
        if(BINARY_EXTENSIONS.includes(ext)) return self.readBinaryFile(file);
        if(TEXT_EXTENSIONS.includes(ext)) return self.readTextFile(file);
        return self.unsupportedFormat(file.name);
    }
    toBlob(buffer, type) {
        const self = this;
        return new Blob([buffer], {type: type ?? self.Type.OctetStream});
    }
    save(buffer, name, type) {
        const blob = buffer instanceof Blob ? buffer : this.toBlob(buffer, type);
        const mimeType = type ?? (blob.type || this.Type.OctetStream);
        if(typeof this.exporter === 'function') {
            return Promise.resolve(this.exporter(blob, name, mimeType)).catch(err => {
                console.warn(':file :export', err);
                this._downloadBlob(blob, name);
            });
        }
        this._downloadBlob(blob, name);
        return Promise.resolve();
    }
    _downloadBlob(blob, name) {
        const a = document.createElement('a');
        a.style.display = 'none';
        const url = window.URL.createObjectURL(blob);
        a.href = url;
        a.download = name;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => window.URL.revokeObjectURL(url), 1000);
    }
    download() {
        const self = this;
        return function (buffer, name, type) {
            return self.save(buffer, name, type);
        };
    };
}

const fileHandler = new FileHandler();

export { fileHandler };
