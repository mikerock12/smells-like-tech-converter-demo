import { playerModule } from "./native";

export async function openStereoWorklet(context: AudioContext) {
  const [wasm] = await Promise.all([playerModule(), context.audioWorklet.addModule("/motores/player/dsp-worklet.js")]);
  const node = new AudioWorkletNode(context, "slt-player-stereo", {
    outputChannelCount: [2], channelCount: 2, channelCountMode: "explicit", processorOptions: { module: wasm },
  });
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    await new Promise<void>((resolve, reject) => {
      node.port.onmessage = ({ data }) => { if (data.ready) resolve(); };
      node.onprocessorerror = () => reject(new Error("AudioWorklet"));
      timer = setTimeout(() => reject(new Error("AudioWorklet timeout")), 5000);
    });
    return node;
  } catch (error) {
    node.port.postMessage({ close: true });
    throw error;
  } finally { clearTimeout(timer); }
}
