import { useEffect, useRef, useState } from 'react';

export default function VoiceQuestionButton({ disabled, onTranscript }) {
  const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
  const active = useRef(null);
  const [listening, setListening] = useState(false);
  const [feedback, setFeedback] = useState('');

  useEffect(() => () => {
    const recognition = active.current;
    if (!recognition) return;
    active.current = null;
    recognition.abort();
  }, []);

  if (!SpeechRecognition) return null;

  const toggle = () => {
    if (active.current) {
      active.current.stop();
      return;
    }

    const recognition = new SpeechRecognition();
    recognition.lang = 'en-IN';
    recognition.continuous = false;
    recognition.interimResults = false;
    active.current = recognition;
    setListening(true);
    setFeedback('Listening for your question.');

    recognition.onresult = (event) => {
      if (active.current !== recognition) return;
      const transcript = event.results[event.resultIndex]?.[0]?.transcript.trim();
      if (transcript) {
        onTranscript(transcript.slice(0, 300));
        setFeedback('Review the question, then choose Ask.');
      }
    };
    recognition.onerror = (event) => {
      if (active.current !== recognition) return;
      setFeedback(event.error === 'not-allowed' || event.error === 'service-not-allowed'
        ? 'Microphone access was denied. You can type your question.'
        : 'Voice input is unavailable. Try again or type your question.');
    };
    recognition.onend = () => {
      if (active.current !== recognition) return;
      active.current = null;
      setListening(false);
      setFeedback((message) => message === 'Listening for your question.'
        ? 'No question was heard. Try again or type it.'
        : message);
    };

    try {
      recognition.start();
    } catch {
      active.current = null;
      setListening(false);
      setFeedback('Could not start voice input. You can type your question.');
    }
  };

  return (
    <div className="ask-voice">
      <button type="button" className="btn btn-secondary" onClick={toggle} disabled={disabled && !listening}>
        {listening ? 'Stop listening' : 'Speak question'}
      </button>
      <p className="muted-note" role="status">{feedback}</p>
    </div>
  );
}
