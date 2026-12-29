// @description Draws a theme's @shader background behind Discord on Android. Test version
// @version 0.1.4
// @author Retro, from shader-background by acasamit and mantikafasi
// @platform android-arm64
// @permissions gateway native
// @warning Downloads and runs native code inside Discord to draw background shaders

// Only the exact library this was built with loads, wherever the link goes.
const SHA256 = "385ec318350c0f9027cf866ca22bd8a193ddedd01f4d6b6a937b5071fcbe96e5";
const LINK = "https://raw.githubusercontent.com/RetroTheNoobie/shader-background-phone/v0.1.4/dist/shader-background-phone-arm64.so";

const say = (text) => phoenix.ui.toast("Shader background: " + text);
// Built with a link, there is nothing to set.
const settings = LINK ? { link: LINK } : phoenix.settings.define({
  link: {
    type: "text",
    title: "Library link",
    description: "Paste the link of shader-background-phone-arm64.so, then press enter",
    default: "",
    onChange: (link) => start(link).catch((error) => say(error?.message ?? String(error))),
  },
});

// Only what the shader reads: whole events are big, and turning them into text slows Discord down.
const who = (user) => user && { id: user.id };
const brief = (p) => ({
  session_id: p.session_id, user: who(p.user), user_id: p.user_id, channel_id: p.channel_id, author: who(p.author), guild_id: p.guild_id,
  mentions: p.mentions?.map(who), mention_everyone: p.mention_everyone,
});

let started = false;

async function start(given) {
  const link = (given ?? settings.link ?? "").trim();
  if (started) return;
  if (!phoenix.native) return say("allow its native code first");
  if (!link.startsWith("https://")) return say("paste the library link in its settings");
  started = true;
  let id;
  try {
    id = await phoenix.native.load(link, SHA256);
  } catch (error) {
    started = false;
    phoenix.log.error(String(error?.message ?? error));
    return say(error?.message ?? String(error));
  }
  const tell = (name, data) => phoenix.native.call(id, "sunbird_shader_event", name + "\n" + data);
  const me = phoenix.here?.().userId;
  if (me) tell("current-user", me);
  for (const [event, name] of [["ready", "READY"], ["messageCreate", "MESSAGE_CREATE"], ["typingStart", "TYPING_START"], ["voiceStateUpdate", "VOICE_STATE_UPDATE"]]) {
    const sig = phoenix.gateway[event];
    if (sig) phoenix.on(sig, (payload) => tell(name, JSON.stringify(brief(payload))));
  }
  say("library loaded");
  await phoenix.sleep(12000);
  // Sunbird paints a theme it sees a shader in with solid colors, so point to the copy that isn't.
  const themes = phoenix.themes?.list() ?? [];
  const on = themes.find((theme) => theme.active);
  const copy = on && themes.find((theme) => theme.id === on.id.replace(/\.theme\.css$/, ".phone.theme.css"));
  if (copy && copy.id !== on.id) return say(`pick "${copy.name}" in Themes`);
  const [frames, wanted, problem, stage] = (phoenix.native.call(id, "sunbird_shader_status") ?? "0\n0\n").split(/\n/, 4);
  phoenix.log.info(`frames ${frames}, shader ${wanted}, problem: ${problem || "none"}, ${stage}`);
  if (problem.startsWith("Discord closed")) return say(problem);
  if (wanted !== "1") return say(problem || "this theme has no shader, pick one marked (phone) in Themes");
  say(frames === "0" ? `not drawing. ${problem || "No error given"} (${stage})` : `drawing (${stage.split(", ").slice(1).join(", ")})`);
}

// Whatever goes wrong shows on screen instead of vanishing.
start().catch((error) => say(error?.message ?? String(error)));
