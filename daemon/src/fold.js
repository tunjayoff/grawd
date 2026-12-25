/**
 * What texts are compared by when somebody searches. macOS may store "ü" as two characters, and nobody types accents on
 * purpose; Turkish has four letters i that lower case alone does not bring together.
 */
export const fold = (text) => text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replaceAll('ı', 'i');
