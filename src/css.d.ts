declare module '*.css';
// a file the build copies, imported as its URL (Vite ?url)
declare module '*?url' { const url: string; export default url; }
